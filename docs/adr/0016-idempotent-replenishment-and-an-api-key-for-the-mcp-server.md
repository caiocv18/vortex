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

## References

- [ADR 0015](0015-read-only-mcp-server-in-the-application-service.md)
- [Roles and permissions](../security/roles.md)
- Spring AI reference, "Stateless Streamable-HTTP MCP Servers"
- Model Context Protocol specification, "Tools" and "Transports"
