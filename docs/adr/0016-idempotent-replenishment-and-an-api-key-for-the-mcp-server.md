# 16. An idempotent replenishment tool and an API key for the MCP server

- **Status:** Accepted
- **Date:** 2026-12-15

## Context

[ADR 0015](0015-read-only-mcp-server-in-the-application-service.md) published six read-only tools and left three things for this step: the tool that writes, a credential for a machine, and the session limit that one signed-in user could fill. Turnward's replenishment agent ends in a stock entry, and an agent repeats a call whenever it does not know whether the previous one arrived.

Facts that shaped this decision, as of 2026-12-15:

- `Produto` had no lock and no version. Two simultaneous movements on one product read the same balance, and the last write erased the other. With the lock removed, the new concurrency test loses stock on H2 and on PostgreSQL.
- Movement ids come from a sequence, so Hibernate delays the `INSERT` until commit, and `MovimentoEstoqueService` publishes to the broker before that. A unique key alone would refuse the duplicate row after its events had left.
- A movement can be edited and deleted over REST.
- The asynchronous SQS path returns a movement without an id.
- Spring AI 2.1 also has a Streamable HTTP transport without sessions, and this server sends no notification and asks the client nothing.

## Decision

- **`propor_reposicao(produtoId, quantidade, justificativa, chaveIdempotencia)`** records an `ENTRADA` immediately, with `@CanWrite`, `readOnlyHint=false`, `destructiveHint=true` and `idempotentHint=true`. Human approval lives in Turnward: hints are metadata a client may ignore. It always writes synchronously, even with the SQS path on.
- **The key lives in its own table, `reposicao`,** with the request, the reason, the user and the movement id, and no foreign key. The unique row is flushed before the movement exists, so a simultaneous duplicate waits on the constraint and fails before any event is published; the service then tries once more in a new transaction and finds the first result.
- **A repeated key** returns the same movement with `repetida=true`. With another product or quantity it is refused as a conflict. If someone deleted the movement, it is refused as undone, and the stock does not move. The first reason is the one kept.
- **Every stock movement locks the product row:** create, update, delete and the SQS consumer read it through `ProdutoRepository.buscarParaAtualizar`. Update and delete lock the movement row first and then its products in id order, all before loading the movement: a product swap that commits while they wait would otherwise leave them changing a product they never locked, and a locking query does not refresh an entity the session already holds. Undoing an entry that was already sold is refused with `400` instead of failing at commit.
- **At most 1,000 units per call** (`vortex.mcp.reposicao.max-quantidade`). Refusals meant for the caller use `ReposicaoRecusadaException`, the second exception whose message reaches the client.
- **An API key next to the JWT:** `X-API-Key`, from `VORTEX_MCP_API_KEY`, checked by `McpApiKeyFilter` on `/mcp` only. It carries the role `USER` and the user name `mcp:agente`, which registration cannot produce. When the header is present it decides: a wrong key is `401` even with a valid JWT. Empty means JWT only; under 32 characters stops the boot.
- **No sessions:** `spring.ai.mcp.server.protocol=STATELESS`. This replaces the session expiry and cap of ADR 0015, and its rule for the `ASYNC` dispatch, which the new transport does not need. The 64 KB limit stays, and `GET` and `DELETE` answer `405`.
- **Still off outside `dev`:** nothing changes in `prd` and `cloud`, and the `cloud` chain denies `/mcp` to the API key too.

## Alternatives considered

- **Key and reason as columns of `movimento_estoque`:** less code, but deleting a movement would free its key, and a retry would bring back the entry a person had undone.
- **Returning the original on a key with other data:** simpler, and the agent could believe it replenished 50 when the record says 20.
- **`mcp-server-security` (0.1.15):** it brings session binding and an origin list. One key, one role and no session need neither, and it would be another pre-1.0 project to wait for at each Spring Boot upgrade.
- **The API key replacing the JWT:** one path less, but every caller would share one role and one name.
- **`@Version` on `Produto`:** optimistic locking turns a race into an error that every caller must retry. The row lock makes the second movement wait.
- **A session cap per user:** the transport does not report when a session expires, so the count would drift.

## Consequences

- The agent's client needs no session and no token refresh. Server-initiated requests (elicitation, sampling) are not available; asking a person through MCP would need another transport.
- Movements on one product now run one at a time. Events are still published inside the transaction, so a broker that is down holds the product row for as long as the producer blocks (60 seconds with Kafka).
- `PUT /api/produtos/{id}` writes the absolute balance the client sent and can still erase a replenishment. A lock does not fix that; only a contract without the balance would.
- Keys are global and never expire. The table grows by one row per replenishment.
- There is one API key: rotating it means a restart, and every agent has the same name in the events.
- On Oracle (`prd`) the table comes from `ddl-auto=update`. No test covers that database.

## Amendment (2026-12-22): a product can be edited without its balance

`PUT /api/produtos/{id}` no longer needs `quantidadeEmEstoque`. Without it, the service keeps the balance of the database, read with the same row lock as the movements, so an edit and a movement at the same moment both count. The lock alone was not enough before, because the balance came from the client.

The product screen stopped sending it. It only showed the balance, and sending it back could erase a replenishment made while the dialog was open. A client that still sends the balance overwrites it, as before.

## Amendment (2026-12-22): the movement queue recognizes a repeated message

The asynchronous mode (`SQS_PROCESSAMENTO_ASSINCRONO_ENABLED`) has the same problem: SQS delivers at least once. Its consumer records each `operationId` in its own table, `operacao_processada`, in the transaction of the movement and with no link to it, so the mark also survives the deletion of the movement. It differs from the replenishment in two ways. It keeps only the id, because the application creates a new one for each movement. And a repeated message ends without an error, which is what takes it out of the queue; the log keeps its content.

## Amendment (2026-12-28): a movement can carry an idempotency key

`POST /api/movimentos` still had the problem that `propor_reposicao` was built to avoid: a caller that got no answer could not repeat the request without risking a second movement. It now takes an optional `Idempotency-Key` header with a UUID. Without the header, nothing changes.

- **Its own table, `movimento_idempotente`.** `reposicao` requires a reason and only records entries. The rules are the same: the request is stored next to the key, there is no foreign key, the unique row is flushed before the movement exists, and a violation gets one more attempt in a new transaction.
- **The key is unique per user**, while the keys of `propor_reposicao` are global. The same key from someone else is another request, so nobody receives another person's movement.
- **A repeated key with the same product, type and quantity** answers `201` with the movement it recorded and publishes nothing. The body is the movement as it is now, so an edit made in between shows. With other data, or after someone deleted the movement, the answer is `409` with `IDEMPOTENCY_KEY_CONFLICT`. A refused request (not enough stock, a missing product) rolls back and does not spend the key.
- **A key that is not a full UUID is refused** with `400` and `INVALID_PARAMETER`. The application reads the header as text and checks it: Spring would take an empty header for a missing one, and `UUID.fromString` accepts short and long groups, so two different keys could become the same.
- **In the asynchronous mode** the row has no movement id, because the queue consumer writes the movement later. A repeated request gets the same answer and sends no second message. The `operationId` of the message is a name-based UUID of the user, the key, the product, the type and the quantity: 36 characters, the size of its column. The user is there because `operacao_processada` is shared by all of them. This id is what stops the second message when the first one left and the commit failed. A deleted movement is not noticed there: the repeated request answers `201`, and nothing is written.
- **A failed commit in that mode also loses the row of the key**, so the same key with other data gets `201` instead of `409`. The data is part of the `operationId` for this case: both messages are recorded. With one id for both, the consumer would drop the second to arrive as a repeat, and a request answered with `201` could vanish. An extra movement shows in the list, and a person can delete it.
- **The movement screen** creates a key each time its dialog opens and keeps it while the person tries again. Outside HTTPS and localhost the browser has no `crypto.randomUUID`, and the screen sends no key.
- The date of a new movement now stops at the microsecond, which is what the column holds, in the queue consumer too. Before, the answer to the creation and the event had nanoseconds that no later read returned.
- The table grows by one row per movement that carries a key, and the rows never expire.
- **Personal data:** each row holds the user name in clear and outlives the movement. `movimento_estoque` has no user, so until now the application only stored who asked for a replenishment. A retention period is still to be decided.
- **The user name stays out of the log on PostgreSQL.** Two simultaneous requests with one key violate the unique constraint, and Hibernate logs the database error at `WARN`. The detail of that error holds the values of the row, so the `postgres` profile turns it off for every error (`logServerErrorDetail=false`). The message still names the constraint. H2, the database of `dev`, has no such switch and writes the values.

## References

- [ADR 0015](0015-read-only-mcp-server-in-the-application-service.md)
- [Roles and permissions](../security/roles.md)
- Spring AI reference, "Stateless Streamable-HTTP MCP Servers"
- Model Context Protocol specification, "Tools" and "Transports"
