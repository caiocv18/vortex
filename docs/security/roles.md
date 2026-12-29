# Roles and permissions

The main application (Spring Boot) authorizes every `/api/**` request with the roles the authorization service (Quarkus) returns when it validates the JWT. `JwtAuthenticationFilter` maps each role to a `ROLE_<name>` authority, and method security (`@PreAuthorize`) checks it on the controller.

While the authorization service is unreachable, `AuthServiceClient` falls back to checking the JWT locally (`AuthTokenVerifier`), and the roles then come from the token's `roles` claim as issued at login. A role removed in the database keeps applying in that degraded mode until the access token expires (15 minutes).

## Matrix

| Endpoint | VIEWER | USER | MANAGER | ADMIN |
|---|:---:|:---:|:---:|:---:|
| `GET /api/tipos-produto`, `/api/produtos`, `/api/movimentos` (list, paged on products and movements whatever the filters, and `/{id}`) | yes | yes | yes | yes |
| `GET /api/relatorios/**` | yes | yes | yes | yes |
| `GET /api/previsoes` (weekly forecasts of a product) | yes | yes | yes | yes |
| `POST /api/previsoes/lote` (stores a batch of weekly forecasts) | no | yes | yes | yes |
| `POST`, `PUT`, `DELETE` on `/api/tipos-produto`, `/api/produtos`, `/api/movimentos` | no | yes | yes | yes |
| `/api/queues/**` (queue monitoring and `POST /{nomeFila}/test-message`) | no | no | no | yes |
| Purchase order approval (planned, not implemented yet) | no | no | yes | no |

- No token, or a token the authorization service rejects: `401`.
- A valid token whose validation response carries no `roles`, or an empty list: the user is authenticated with no authority, so every endpoint above answers `403`. Until 2026-11 the filter assumed `USER` when the key was missing.
- `/health` is public. `/api/test/**` and Swagger (`/swagger-ui`, `/v3/api-docs`) stay outside this matrix and are open without a token in every profile except `cloud`. The H2 console is open without a token only where it is switched on (`dev` and `dev,leve` on H2); `prd` and any composition with `postgres` switch it off.
- In `cloud` none of them is even registered, and the security chain still denies them, together with any other path outside `/api/**` and `/health`: `401` without a token, and `401` or `403` with one, never `2xx`. `CloudProfileSecurityIntegrationTest` proves `cloud`, and `DevProfileOpenEndpointsIntegrationTest` proves `dev`.

## MCP tools

The application service also publishes tools for agents at `/mcp` ([ADR 0015](../adr/0015-read-only-mcp-server-in-the-application-service.md), [ADR 0016](../adr/0016-idempotent-replenishment-and-an-api-key-for-the-mcp-server.md)), with the same token and the same roles, or with an API key. The server is on in `dev` and off elsewhere unless `VORTEX_MCP_ENABLED=true` reaches the process (the Compose files do not pass it).

| Tool | VIEWER | USER | MANAGER | ADMIN |
|---|:---:|:---:|:---:|:---:|
| `consultar_saldo`, `listar_movimentos`, `relatorio_produtos_por_tipo`, `relatorio_lucro_por_produto`, `prever_demanda` | yes | yes | yes | yes |
| `propor_reposicao` (writes a stock entry) | no | yes | yes | yes |
| `status_filas` | no | no | no | yes |

- The API key (`X-API-Key`, from `VORTEX_MCP_API_KEY`) has the role `USER` and the user name `mcp:agente` (registration refuses the colon, so no person can take it), and is valid on `/mcp` only. A wrong key is `401` even next to a valid token; without the variable every key is refused.
- No credential, or a rejected one: `401`, before any MCP message is read. In `cloud` the chain denies `/mcp` with or without a token or API key, even with the server on.
- A role that may not use a tool gets HTTP `200` with `isError: true` and "Access Denied" in the result, because the refusal happens inside the MCP call. Every authenticated user, even with no role, can list the tools.
- The annotations sit on `VortexMcpTools`: `@CanRead` on the class, `@CanWrite` on `propor_reposicao` and `@AdminOnly` on `status_filas`. The services it calls have none.
- `EndpointAuthorizationCoverageTest` does not see `/mcp`. `VortexMcpServerIntegrationTest` holds this matrix and fails on a tool without a row or a role that passes or is refused against it; `McpFechadoNoCloudIntegrationTest` proves `cloud` with the server forced on.

## Alerting service

The alerting service (Kotlin, port 8082) checks the same token the same way: `ValidadorTokenAuth` calls `validate-token`, and only when that call fails (connection, timeout, an error status or an unreadable body) it falls back to `VerificadorTokenLocal`, which checks RS256, issuer, expiration, `email`, `type` and `active` with the authorization service's public key. A `valid: false` answer is final. Unlike the application service there is no circuit breaker or retry: each request pays at most the 3-second timeouts while the authorization service hangs. The annotations are `@PodeLer` and `@PodeEscrever`, with the same role lists as `@CanRead` and `@CanWrite`.

| Endpoint | VIEWER | USER | MANAGER | ADMIN |
|---|:---:|:---:|:---:|:---:|
| `GET /api/regras`, `/api/regras/{produtoId}`, `GET /api/alertas` | yes | yes | yes | yes |
| `PUT`, `DELETE /api/regras/{produtoId}`, `PATCH /api/alertas/{id}/reconhecimento` | no | yes | yes | yes |

- No token, a token the authorization service rejects, or a header without `Bearer`: `401`. A user with no role: `403`.
- `/actuator/health` is public; every other path outside `/api/**` is denied (`401` without a token, `403` with one), in every profile.
- `AutorizacaoIntegrationTest` holds this matrix: it fails on an `/api` handler without `@PreAuthorize`, on a route missing from the matrix, and on any role that passes or is refused against it, over the real security chain.

## Decisions

- **Roles are listed explicitly, with no `RoleHierarchy`.** A hierarchy (ADMIN > MANAGER > USER > VIEWER) would let ADMIN approve purchase orders, which the matrix keeps for MANAGER: the agent proposes, a manager approves.
- **The CRUD controllers fail closed.** They carry `@CanWrite` at class level and each read handler opts into `@CanRead`, so a handler added without an annotation needs write access instead of opening up to VIEWER.
- **Public sign-up gets `USER`, or `VIEWER` where the deployment asks for it.** The authorization service reads `auth.registration.default-role`, set by `AUTH_DEFAULT_ROLE`, with `USER` as the default. Any other value (`ADMIN`, `MANAGER`, an empty one or a typo) stops the boot in every profile (`RegistrationRole`), so a configuration mistake cannot turn every new account into an administrator. The setting applies to new accounts only; the existing ones keep their roles. If the role has no row in `auth.roles`, the account gets no role and the service logs an error, with no fallback to `USER`. The roles come from the Flyway migration `V5__Seed_default_roles.sql`. Before it, only the `import.sql` seeded them, and Hibernate loads that file in tests only: outside tests `auth.roles` was empty and every sign-up got no role, which went unnoticed while the app checked no role. `V5` also gives `USER` to every existing user left without one. The public demo hands out `VIEWER`: `infra/cloud/compose.yml` sets `AUTH_DEFAULT_ROLE: VIEWER` on the authorization service, written there and not taken from a variable with a default. The authorization image that file names today is older than the setting and ignores it, so a new account there still gets `USER`, until the tag moves to a build that reads it. The `cloud` profile does not set the role, because it only hardens the main app. A variable that never reaches the process is not an error: the default applies and every new account gets `USER`, with no warning.

## Where it lives

- Annotations: `@CanRead`, `@CanWrite` and `@AdminOnly` in `backend/vortex-application-service/src/main/java/br/com/vortex/application/config/security/`.
- Guard test: `EndpointAuthorizationCoverageTest` encodes this matrix. It resolves each `/api/**` handler's effective `@PreAuthorize` (other than `/api/test/**`) with the scanner method security uses and evaluates it for every role. It fails when a handler has none, when an authenticated user with no role passes, when the route is not in the matrix, or when a role passes or is refused against the matrix. A new route needs a row here and in `expectedRoles()`.
- Behaviour test: `RoleAuthorizationIntegrationTest` drives the real filter chain over HTTP, with a mocked validation response per role, and proves every cell: `2xx` for each "yes" (including a full create, update and delete per writer role and resource) and `403` for each "no", plus `401` without a token.
- Error handling: `GlobalExceptionHandler` catches `Exception`, so it rethrows `AccessDeniedException` and `AuthenticationException`; without that, a role denial would come back as `500`.

## Trying other roles locally

There are no seed users anywhere: the authorization service's tests seed only the `USER` and `ADMIN` roles and create their own users. A local account signs up as `USER`, or as `VIEWER` when `AUTH_DEFAULT_ROLE=VIEWER` reaches the authorization service: `start-vortex.sh` hands it over from the shell, but `docker-compose.auth.yml` does not pass it to its container. To try another role, change its row in `auth.user_roles` in the auth database (role ids are in `V5__Seed_default_roles.sql`); the next request picks it up, because `validate-token` reads the roles from the database.
