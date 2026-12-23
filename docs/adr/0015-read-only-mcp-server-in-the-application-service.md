# 15. A read-only MCP server inside the application service

- **Status:** Accepted
- **Date:** 2026-12-15

## Context

Turnward, the agent project that operates this demo, must work on Vortex only through the Model Context Protocol (MCP). It needs the stock balance, the movements, the two reports, a demand forecast and the messaging configuration. Writing (a replenishment proposal) and a machine credential come in a second step.

Facts that shaped this decision, as of 2026-12-15:

- The application service runs Spring Boot 4.2.0. Spring AI 2.1.0 is compiled against Boot 4.2.0 and the MCP Java SDK 2.2.0; the 2.0 line targets Boot 4.1.
- The Spring AI starter publishes `/mcp` as a `RouterFunction`, outside `/api/**`. The local security chain ends in `anyRequest().permitAll()`, and that chain also serves `prd`: adding the starter alone would publish the reports with no token.
- The services carry no `@PreAuthorize`; only the controllers do. A tool that calls a service skips authorization unless the tool has its own.
- `ProdutoService.buscarPorId` is cached, and no stock movement evicts the entry. With Redis the balance can be 30 minutes old.
- `QueueMonitoringService.obterStatusSistema` publishes a test message on every call, and `listarFilas` returns fixed counts.

## Decision

- **In the application service, over Streamable HTTP:** `spring-ai-starter-mcp-server-webmvc`, synchronous, at `/mcp`, six tools in `br.com.vortex.application.mcp.VortexMcpTools` and no resource, prompt or completion. `spring.ai.mcp.server.protocol=STREAMABLE` is written out, because without the key the auto-configuration starts the older SSE transport, whatever its metadata says.
- **Off by default:** the base profile turns the server off and `dev` (so also light mode) turns it on. `VORTEX_MCP_ENABLED` overrides both for a backend on the host; the Compose files do not pass it to the container, so the Docker stack stays off until the second step. The `cloud` chain denies `/mcp` even with the server on.
- **The same token and roles as the REST API:** `/mcp` needs a valid JWT. `@CanRead` on the tools class covers every tool, including a future one, and `status_filas` is `@AdminOnly`, like `/api/queues/**`.
- **Read-only in fact, not only in the hint:** every tool declares `readOnlyHint=true` and `destructiveHint=false`. `status_filas` reports the broker in use and the configuration flags, and never reaches a broker; `consultar_saldo` reads the database without the cache.
- **Limits and units in the tool:** `listar_movimentos` returns at most 50 rows, cut in the tool, because the cap of 100 lives in Spring's web argument resolver and does not apply here. The descriptions state unit, limit, time zone and what each number does not mean.
- **A provisional forecast that says so:** `prever_demanda` is the mean of the last 28 days of outgoing movements and returns `fonte=media_movel`, the number of movements and the first and last date in the window.
- **No internal detail in errors:** Spring AI sends the exception message and its root cause to the client, and `GlobalExceptionHandler` never sees them. Of what a tool throws, only "not found" messages pass; any other failure returns an error id, and the detail goes to the log. Two refusals happen before the tool runs and carry their own text: "Access Denied" for a role, and the schema or range error for an argument.
- **A bounded transport:** idle sessions expire after 30 minutes (the default is never) and at most 100 exist (the default is 100,000); a POST must declare its length and stay under 64 KB, because the transport reads the whole body and keeps the client's `initialize` data; `GET /mcp` answers 405, as the specification allows. That GET opens a listening stream for notifications this server never sends: it held the connection of a client that was gone and made the application wait 30 seconds to shut down. No property covers any of these, so they live in `McpServerConfig`.

## Alternatives considered

- **A separate MCP service calling the REST API:** isolates the dependency, but costs another JVM in a system sized for about 650 MB and a second place to keep the role matrix.
- **`/mcp` open on `dev` until the API key exists:** one line less, and one profile mistake away from publishing profit figures.
- **An API key now:** the client that needs it arrives with the write tools, so the key and its role are decided then.
- **Delegating `status_filas` to the existing methods:** one publishes a message, the other reports numbers nobody measured, and an agent would act on them.
- **Five tools, without the forecast:** the trained forecast is planned for February 2027; the moving average fixes the tool's contract before it.

## Consequences

- `EndpointAuthorizationCoverageTest` only walks `/api/**`. `VortexMcpServerIntegrationTest` holds the tool matrix of [roles.md](../security/roles.md) and fails on a tool without a row.
- Each answer is a server-sent event stream that ends in an ASYNC dispatch, where `JwtAuthenticationFilter` does not run. The local chain permits that dispatcher type: without it every call logged "response is already committed". The dispatch only exists after the original request passed the rules.
- A refused tool answers HTTP 200 with `isError`, not 403. Any authenticated user can list the tools, whatever the role.
- Any signed-in user can fill the 100 sessions and lock other agents out for up to an hour. Acceptable while the server runs only in `dev`; the second step must revisit it.
- The access token lasts 15 minutes, so a long-lived client must refresh it until the API key exists.
- The results leave out `valorFornecedor` to keep the answer short, not to protect it: `VIEWER` reads it over REST, and it can be derived from the sale price.
- With the seed the forecast is 0, because its sales are from 2023. After a bulk load every sale carries the date of the load, and the mean is inflated.
- The cache behind `GET /api/produtos/{id}` keeps its staleness; this record does not fix it.
- A Spring Boot minor upgrade now waits for the matching Spring AI line. `swagger-annotations-jakarta` is pinned to the version springdoc asks for, because Maven would pick Spring AI's older one.

## Amendment (2026-12-22): a stock movement clears the cached product

Every movement now clears the product it changed, and every write of a product type clears the types. The balance behind `GET /api/produtos/{id}` is stale in two cases only, for up to the 30 minutes of its time to live: the clear failed because Redis was down, or a read that raced the movement stored the balance it had just read. `consultar_saldo` still reads the database.

## References

- [Roles and permissions](../security/roles.md)
- [ADR 0002](0002-explicit-role-matrix-without-hierarchy.md)
- Spring AI reference, "Streamable-HTTP MCP Servers" and "Customizing the Server and the Transport"
- Model Context Protocol specification, "Tools" and "Transports"
