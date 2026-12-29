# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Common Commands

### Development Setup
```bash
# Quick start (recommended) - Starts all services (interactive)
./start-vortex.sh

# Lightest run (light mode, H2, no messaging, no prompts): ~650 MB for the whole system
./start-vortex.sh --modo leve -e dev -m none --no-interaction

# Hot reload (dev mode)
./start-vortex.sh -e dev -r dev -m none

# Manual setup - Main application only
cd backend/vortex-application-service && ./mvnw spring-boot:run
cd frontend/vortex-application-service && npm ci && npm run dev

# Complete setup with authentication - All services
cd backend/vortex-authorization-service && ./mvnw quarkus:dev
cd frontend/vortex-authorization-service && npm ci && npm run dev
cd backend/vortex-application-service && ./mvnw spring-boot:run
cd frontend/vortex-application-service && npm ci && npm run dev
```

Toolchain: Java 27 via SDKMAN (`sdk use java 27.0.1-tem`), Node.js 26 via nvm (`nvm use 26`), Docker Engine with Compose v2 (`docker compose`, never the v1 `docker-compose`). Both backends ship `./mvnw` (Maven 3.10.3), which checks the downloaded distribution against `distributionSha256Sum` in `.mvn/wrapper/maven-wrapper.properties`; bump the checksum together with the Maven version, or the wrapper refuses the download. The wrapper needs `unzip`: without it (as in `eclipse-temurin:27-jdk`) it silently downloads the `.tar.gz` instead and rejects it against the zip's checksum, so both Dockerfiles that run the app's wrapper install `unzip` in their build stage (wrapper 3.3.4 accepts only a `*-bin.zip` URL). The launcher loads SDKMAN and nvm itself, because `.bashrc` returns early in non-interactive shells.

### Build Commands
```bash
# Backend - Main Application Service (Spring Boot)
cd backend/vortex-application-service
./mvnw clean install          # Build project
./mvnw spring-boot:run        # Run development server
./mvnw spring-boot:build-image # Build Docker image

# Backend - Authorization Service (Quarkus)
cd backend/vortex-authorization-service
./mvnw clean install          # Build project
./mvnw quarkus:dev            # Run development server
./mvnw package                # Package application (target/quarkus-app/quarkus-run.jar)

# Frontend - Main Application (Vue.js)
cd frontend/vortex-application-service
npm run build                 # Production build
npm run type-check            # TypeScript validation
npm run lint                  # ESLint with auto-fix
npm run generate-api          # Regenerate API client from OpenAPI spec

# Frontend - Authorization (React)
cd frontend/vortex-authorization-service
npm run build                 # Production build
npm run lint                  # ESLint, no auto-fix, fails on any warning (lint:fix fixes)
npm run test                  # Vitest unit tests
```

### Testing Commands
```bash
# Backend - Main Application tests
cd backend/vortex-application-service
./mvnw test                   # All tests
./mvnw test -Dtest=*ControllerTest # Controller tests only
./mvnw verify                 # Tests + JaCoCo report + line coverage gate (what CI runs)
./mvnw verify -Djacoco.line.minimum=0.99 # Prove the gate fails

# Backend - Authorization Service tests
cd backend/vortex-authorization-service
./mvnw test                   # All tests

# Backend - Authorization Registration Flow tests (Specialized)
./scripts/run-auth-registration-tests.sh --all      # All registration tests (42 tests)
./scripts/run-auth-registration-tests.sh --unit     # Unit tests only (32 tests)
./scripts/run-auth-registration-tests.sh --integration # Integration tests only (10 tests)
./scripts/run-auth-registration-tests.sh --verbose  # Verbose output
./scripts/run-auth-registration-tests.sh --coverage # With JaCoCo coverage report (HTML, XML, CSV)
./scripts/run-auth-registration-tests.sh --quick    # Skip slow tests
./scripts/run-auth-registration-tests.sh --watch    # Watch mode
./scripts/run-auth-registration-tests.sh --ci       # CI optimized mode (coverage + reports)

# Backend - Authorization Password Recovery Flow tests (Specialized) ✅ 100% ESTÁVEIS
./scripts/run-auth-password-recovery-tests.sh --all        # All password recovery tests (56 tests)
./scripts/run-auth-password-recovery-tests.sh --unit       # Unit tests only (15 tests)
./scripts/run-auth-password-recovery-tests.sh --integration # Integration tests only (15 tests)
./scripts/run-auth-password-recovery-tests.sh --security   # Security tests only (8 tests)
./scripts/run-auth-password-recovery-tests.sh --validation # Validation tests only (18 tests)
./scripts/run-auth-password-recovery-tests.sh --verbose    # Verbose output
./scripts/run-auth-password-recovery-tests.sh --coverage   # With JaCoCo coverage report (HTML, XML, CSV)
./scripts/run-auth-password-recovery-tests.sh --quick      # Skip slow tests
./scripts/run-auth-password-recovery-tests.sh --watch      # Watch mode
./scripts/run-auth-password-recovery-tests.sh --ci         # CI optimized mode (coverage + reports)
# Note: Correções implementadas - Rate limiting, token invalidation, concurrent handling, timing attacks

# Frontend - Main Application tests
cd frontend/vortex-application-service
npm run test:unit             # Vitest unit tests
npm run test:e2e              # Playwright E2E tests

# Frontend - Authorization tests
cd frontend/vortex-authorization-service
npm run test                  # Vitest unit tests
npm run test:coverage         # Coverage report
```

### Environment Management
```bash
# Environment options
./start-vortex.sh -e dev      # Development (H2 database)
./start-vortex.sh -e prd      # Production (Oracle Database Free, main backend in Docker); needs a strong JWT_SECRET
                              # and the two Oracle passwords (no defaults):
                              #   export JWT_SECRET="$(openssl rand -base64 48)"
                              #   export ORACLE_PASSWORD="$(openssl rand -hex 24)" ORACLE_APP_USER_PASSWORD="$(openssl rand -hex 24)"

# Run modes (-r/--modo, default leve; asked right after the environment)
./start-vortex.sh --modo leve # Jars + AOT cache, frontends built and served by one nginx
./start-vortex.sh --modo dev  # Hot reload: spring-boot:run, quarkus:dev, Vite dev servers

# Messaging systems
./start-vortex.sh -m kafka    # With Kafka messaging
./start-vortex.sh -m rabbitmq # With RabbitMQ messaging
./start-vortex.sh -m sqs      # With Amazon SQS
./start-vortex.sh -m none     # No messaging (note: --no-interaction defaults to kafka)

# Service control (the auth backend and auth frontend always start)
./start-vortex.sh --backend-only  # Backend only
./start-vortex.sh --frontend-only # Frontend only
./start-vortex.sh --stop          # Stop all services (pid files, TERM then KILL; compose down without -v)
./scripts/medir-memoria.sh        # Memory table: RSS per process/container, WSL VM, Windows free RAM
```

## Architecture Overview

### System Structure
- **Microservices Architecture**: 5 main services (3 backend + 2 frontend)
  - Main Application Service (Spring Boot - Port 8080)
  - Authorization Service (Quarkus - Port 8081)
  - Alerting Service (Kotlin + Spring Boot - Port 8082), started only with Kafka
  - Main Frontend (Vue.js - Port 5173/4173)
  - Auth Frontend (React - Port 3001)
- **Event-Driven**: Supports Kafka, RabbitMQ, and SQS messaging
- **Multi-Database**: 
  - H2 (development and tests) - Main application data, in memory
  - PostgreSQL (`postgres` profile) - Main application data in the cloud, own database `vortex`, schema by Flyway
  - Oracle (`prd` profile) - Main application data in the Docker production stack
  - PostgreSQL (auth service) - Authentication data
- **Type-Safe**: Auto-generated API clients from OpenAPI specifications
- **Security**: JWT-based authentication with refresh tokens; the main app authorizes by role (VIEWER, USER, MANAGER, ADMIN), matrix in `docs/security/roles.md`

### Backend Architecture

#### Main Application Service (Spring Boot 4.2 - Java 27)
- **Pattern**: Layered architecture (Controller → Service → Repository)
- **Location**: `backend/vortex-application-service/`
- **Key Packages**:
  - `controller/`: REST endpoints for inventory management
  - `service/`: Business logic and messaging integration
  - `repository/`: JPA data access
  - `dto/`: Data transfer objects
  - `model/`: JPA entities (Produto, TipoProduto, MovimentoEstoque, Reposicao, OperacaoProcessada)
  - `config/`: Configuration classes (CORS, messaging, OpenAPI, Security)
  - `factory/`: Message broker factory pattern
  - `chat/`: Guard and read-only connection of the stock chat, off by default
- **Authorization**: every `/api/**` handler (except `/api/test/**`) needs a `@PreAuthorize`, normally through `@CanRead`, `@CanWrite` or `@AdminOnly` in `config/security/`. The CRUD controllers carry `@CanWrite` on the class and `@CanRead` on each GET, so an unannotated new handler requires write access. `EndpointAuthorizationCoverageTest` encodes the matrix: it fails on a handler without `@PreAuthorize`, on one an authenticated user with no role passes, on a route missing from the matrix, and on any role passing or refused against it, so a new `/api` route needs a row in `docs/security/roles.md` and in its `expectedRoles()`. A validation response without `roles` grants no authority (403), never a default role. The roles themselves are seeded by the auth service's Flyway `V5__Seed_default_roles.sql`; its `import.sql` loads in tests only, so a role added there alone never reaches dev, leve or prd
- **Exception handling**: `GlobalExceptionHandler` catches `Exception`, so it rethrows `AccessDeniedException` and `AuthenticationException` for Spring Security to answer 403/401; removing that handler turns every role denial into a 500. In production the 500 carries only a generic message and the error id. Spring MVC's own 4xx exceptions (`ErrorResponse`: `NoResourceFoundException` on a path without a handler, 405 with its `Allow` header, 415, a missing parameter) keep their status, with the status name as `errorCode` and a fixed Portuguese message (`CLIENT_ERROR_MESSAGES`; Spring's own detail is English and echoes the path); an unreadable body is `400` `MALFORMED_REQUEST` without the parser's message, and a parameter that does not convert (`/api/produtos/abc`) is `400` `INVALID_PARAMETER`. Deleting a product with movements, or a type with products, is `409` `RESOURCE_IN_USE`: the service throws `ResourceInUseException` after asking for dependents and again when the foreign key refuses the flushed `DELETE` (a dependent saved in between); a `DELETE` that finds no row, because another one got there first, is the usual `404`. There is no handler for a raw `DataIntegrityViolationException` on purpose: it would answer 409 to a null column too, so an untranslated one stays a 500. Saving works the same way, with `saveAndFlush`: a type name that already exists is `409` `RESOURCE_ALREADY_EXISTS`, and a product whose type was deleted in between is `404`. `ConstraintViolations` reads which constraint failed from Hibernate's cause, because Spring hands a repeated name, an orphan key, a long text and a number too large as the same exception. Text over 255 characters and a price with more than two decimals stop earlier, at the DTO, as `400`; `@Size` needs its `min = 1`, or springdoc lowers the `minLength` that `@NotBlank` gives the contract
- **Cloud events** ([ADR 0018](docs/adr/0018-events-through-sns-and-sqs-in-the-cloud.md)): the `sqs` profile sets `message.broker.type=sns`, so `SnsProducerService` publishes every business event to `VORTEX_SNS_TOPICO_EVENTOS` with `eventType` as a message attribute; without it the factory falls back to the no-op broker and the cloud publishes nothing. The AWS auto-configurations turn on with `sqs.enabled` or `sns.enabled` (`OptionalIntegrationsAutoConfigurationFilter`). Queues are never created by the app (`queue-not-found-strategy=fail`): Terraform creates them in `infra/terraform/demo/messaging.tf`, where a new subscriber also gets its queue, filter and role entry
- **Production and cloud**: `config/DeploymentProfiles` is the only place that decides them, with `Environment.matchesProfiles` (whole profile names, so `preprod` is not production). Production is `prd | prod | production | cloud`; `GlobalExceptionHandler` and `SecurityConfigurationValidator` use it, and the validator then fails the boot on a weak `JWT_SECRET`, an in-memory H2 or a weak datasource password (under 12 characters, only letters or only digits, or containing `password` or `admin`; the password of the chat role too, with the chat on). The validator is an `ApplicationRunner`, so it runs after Flyway has connected; `DatasourcePasswordCheck`, a `BeanFactoryPostProcessor`, stops the boot before any bean exists when `spring.datasource.password` points to an unset variable (the Spring Boot binder would otherwise hand the literal `${VORTEX_DB_PASSWORD}` to the datasource as the password)
- **Cloud profile** (`application-cloud.properties`, the public demo): Swagger, `/v3/api-docs` and the H2 console off, `TestController` absent (`@Profile("!cloud")`), and `SecurityConfig` switches to a chain that permits `/health` and the ERROR dispatch, requires a token on `/api/**`, and denies everything else, `/api/test/**` included. Without the ERROR dispatch rule a 403 from `@PreAuthorize` reaches the client as 401. The JWT filter skips `/swagger-ui*` and `/v3/api-docs`, so those answer 401 even with a token. X-Frame-Options stays `DENY` there (`sameOrigin` is for the H2 console elsewhere)
- **CORS**: one `UrlBasedCorsConfigurationSource` in `CorsConfig`, passed explicitly to the security chain (Spring MVC also publishes a `CorsConfigurationSource`, so autodetection would be ambiguous). Origins come from `vortex.cors.allowed-origins`: the local frontends in the base, `VORTEX_CLOUD_CORS_ORIGINS` in `cloud` (empty means no cross-origin access). Never name that variable `VORTEX_CORS_ALLOWED_ORIGINS`: relaxed binding makes it the key itself, so it would replace the list in every profile. No `@CrossOrigin` on controllers: with an empty global list, a handler-level one would open CORS on its own

- **MCP server** ([ADR 0015](docs/adr/0015-read-only-mcp-server-in-the-application-service.md), [ADR 0016](docs/adr/0016-idempotent-replenishment-and-an-api-key-for-the-mcp-server.md)): six read-only tools and `propor_reposicao` in `mcp/VortexMcpTools` at `/mcp` (Streamable HTTP, Spring AI 2.1), off in the base profile and on in `dev` (`VORTEX_MCP_ENABLED`). Authorization lives on the tools (`@CanRead` on the class, `@CanWrite` on `propor_reposicao`, `@AdminOnly` on `status_filas`), since the services have none, and only works through the proxy: keep the class non-final and the tools public. `EndpointAuthorizationCoverageTest` does not see `/mcp`, so a new tool needs a row in `docs/security/roles.md` and in `PAPEIS_POR_TOOL` of `VortexMcpServerIntegrationTest`. Wrap each tool body in `executar(...)`: Spring AI sends exception messages to the client, past `GlobalExceptionHandler`. Optional parameters need `required = false` and a wrapper type (the default is required), and limits are cut in the tool. Only the exceptions of the first `catch` in `executar` reach the client, so their messages carry no internal detail. `McpServerConfig` bounds the transport (64 KB body, `GET` and `DELETE` refused with 405) and stops the boot on an API key under 32 characters. Keep `spring.ai.mcp.server.protocol=STATELESS` (without the key the SSE transport starts; `STREAMABLE` brings back sessions that one user can fill). `McpApiKeyFilter` takes `X-API-Key` (`VORTEX_MCP_API_KEY`, empty means JWT only) on `/mcp` only, as `USER`. `spring-ai.version` moves with the Boot parent (2.1 is for Boot 4.2), and the `swagger-annotations-jakarta` pin with springdoc
- **Stock chat, read-only SQL** ([ADR 0021](docs/adr/0021-read-only-sql-for-the-stock-chat.md)): only the locks exist so far, in `chat/`; there is no model and no route. Off by default (`VORTEX_CHAT_ENABLED`), and on only with the `postgres` profile, where `VORTEX_CHAT_DB_PASSWORD` has no default and stops the boot when it is missing. A query goes through `ConsultaSomenteLeitura`, which is the only class that may use the `chatDataSource`: `SqlGuard` first, then the role `vortex_chat_ro`, and neither is enough alone. The guard is made of lists of what is allowed, never of what is forbidden, and `EscritorDeConsulta` writes the query again from the pieces it knows; what it does not write makes the two texts differ, and the query is refused. So a new function, operator or clause is one more entry there plus its case in `SqlGuardTest`, and a new view column goes into `SqlGuard.VIEWS` too. Parse with `parseStatements`: JSqlParser's `parse` drops whatever follows the first semicolon. The administrator creates the role, never Flyway (the app's user has no `CREATEROLE`). Each chat connection sets the read-only default and the two-second limit itself, and refuses a result over 1 MB (`maxResultBuffer`), because the `LIMIT` counts rows; keep that parameter at the end of the URL, where the driver takes the last value and ignores the pool's property. A connection that returned an error leaves the pool, because the driver keeps the byte count of a query that failed halfway. For the same reason a user in `VORTEX_DB_URL` would win over the role, so the boot checks `current_user`. Boot's `db` health contributor ignores `defaultCandidate = false`, which is why `ChatDataSourceConfig` declares `dbHealthContributor`. `config/JpaRepositoriesConfig` keeps the native queries of the repositories off JSqlParser, which Spring Data would pick up from the classpath; its `@EnableJpaRepositories` leaves the `spring.data.jpa.repositories.*` keys without effect
- **Stock writes**: anything that adds to or subtracts from `quantidadeEmEstoque` reads the product through `ProdutoRepository.buscarParaAtualizar` (row lock), as the first read of that product in the transaction: a locking query does not refresh an entity the session already holds, and `MovimentoEstoque.produto` is EAGER. Changing an existing movement locks its row first (`travarEBuscarProdutoId`), then the products in id order. `ReposicaoService` flushes the unique idempotency key before creating the movement, because the events leave before the commit; keep `saveAndFlush`. `ReposicaoCenarios` runs the same races on H2 and PostgreSQL. `POST /api/movimentos` takes an optional `Idempotency-Key` (a UUID) and goes through `MovimentoIdempotenteService`, on the same pattern with its own table: the key is unique per user, a repeat answers `201` with the same movement and no event, and other data or a deleted movement is `409` `IDEMPOTENCY_KEY_CONFLICT`. In the asynchronous mode its `operationId` is derived from the user, the key and the data of the request: `operacao_processada` is shared by every user, and after a failed commit the same key may come back with other data. `logServerErrorDetail=false` in the `postgres` profile keeps the user name out of the log when two equal keys race. `MovimentoIdempotenteCenarios` covers both databases. A new movement's date is cut to microseconds, so that a repeat returns the same body. `PUT /api/produtos/{id}` takes the same lock and, without `quantidadeEmEstoque`, keeps the balance; the product screen never sends it, and a client that does still overwrites it

#### Alerting Service (Kotlin 2.4 + Spring Boot 4.2, runs on Java 27)
- **What it does**: consumes `vortex.movimento.estoque` with its own group (`vortex-alerting-group`), keeps a minimum stock rule per product (`/api/regras`) and stores an alert (`/api/alertas`) when a movement crosses it downwards: below the minimum, or out of stock. A product already below its minimum raises no new alert per sale. Without a rule, `alerting.quantidade-minima-padrao` (10). [ADR 0013](docs/adr/0013-stock-alerts-in-a-kotlin-service.md)
- **Location**: `backend/vortex-alerting-service/`, sources in `src/main/kotlin/br/com/vortex/alerting/` (`domain/` with the pure rule `AvaliadorEstoque`, `servico/`, `evento/` with the listener, `web/`, `config/`, `seguranca/`)
- **Exactly once per movement**: the movement id goes into `movimento_processado` in the same transaction as the alert, with manual ack. A payload that cannot become a movement is logged and acknowledged; a database failure is not acknowledged and is retried. The value is read as a String and parsed with the service's `JsonMapper`, because the app's serializer writes a `__TypeId__` header with its own Java class
- **Unusual withdrawals and delivery** ([ADR 0017](docs/adr/0017-unusual-withdrawals-and-alert-delivery-from-the-database.md)): a withdrawal above the mean of the product's latest 30 plus three deviations (at least one unit) is `SAIDA_ANOMALA`, silent below ten withdrawals of history; the history is `movimento_processado`, read before the movement is saved. The alert row is the outbox: born `PENDENTE` in the movement's transaction, posted by `NotificadorTurnward` every 2 s to `ALERTING_WEBHOOK_URL` as an Alertmanager v4 payload, outside any transaction; a 4xx other than 408 and 429 is final, anything else (a redirect included) ends the round. The cooldown and the history assume one thread per product: the app keys movement events by `produto-<id>` and the listener has one consumer. Keep `startsAt` from the stored `criado_em` and the numbers in the annotations, never the labels: Turnward derives the turn from the labels and `startsAt`, so a change there opens a second turn on a resend. `marcarNotificacao` updates its two columns only and the entity is `@DynamicUpdate`, so an acknowledgement during the call survives. One hour of cooldown per product and level (`SUPRIMIDA`); an empty URL means `DESLIGADA` and no scheduler
- **SQS in the cloud** ([ADR 0018](docs/adr/0018-events-through-sns-and-sqs-in-the-cloud.md)): the `sqs` profile turns on `MovimentoSqsListener` on `ALERTING_SQS_FILA`, a queue subscribed to the app's SNS topic with raw delivery and a `MOVIMENTO_ESTOQUE` filter. It throws on an invalid payload instead of dropping it, so the message reaches the DLQ on the third receive. Keep `maxConcurrentMessages` and `maxMessagesPerPoll` at 1 (the poll size may not exceed the concurrency, and the cooldown needs one thread per product). `spring.cloud.aws.sqs.enabled` follows `alerting.sqs.enabled`, so no AWS client exists in dev or in the tests
- **Kotlin target**: Boot 4.2.1 manages Kotlin 2.4.21, which still refuses a JVM target of 27 (2.3.21 under Boot 4.1.2 did too), so the bytecode targets 25. `kotlin.jvm.target` (25) goes into the `kotlin-maven-plugin` configuration, because the parent sets `<jvmTarget>${java.version}</jvmTarget>` there and that beats the `kotlin.compiler.jvmTarget` property ("Unknown -jvm-target value: 27"). Move it with the Kotlin the parent manages
- **Schema**: one Flyway migration for H2 and PostgreSQL (`db/migration`), `ddl-auto=validate` in every profile; the `postgres` profile uses its own database `vortex_alertas` (`ALERTING_DB_*`). Entities are plain classes (not data classes), opened by the `all-open` compiler plugin and given a no-arg constructor by `jpa`; enum columns carry `@JdbcTypeCode(SqlTypes.VARCHAR)`, or Hibernate expects a native ENUM on H2
- **Tests and gates**: `./mvnw verify` runs ktlint (`ktlint:format` fixes), unit tests with MockK (Mockito is excluded), an embedded KRaft broker that sends the app's exact JSON with its `__TypeId__` header, Testcontainers PostgreSQL 18.7 (fails without Docker), and JaCoCo at 100% of lines and branches. A `checkNotNull` on a value that is never null leaves a branch nobody can cover: prefer a non-null type or `!!`, which JaCoCo filters
- **Launcher**: started in the dev environment with `-m kafka` only (`alerting_enabled`), as `java -jar` with the `kafka` profile (`leve,kafka` in light mode), no AOT cache; pid in `logs/alerting-backend.pid`
- **Authentication**: `/api/**` takes the auth service's token as the app does (ADR 0013, amendment of 2026-12-10): `ValidadorTokenAuth` calls `validate-token` (`auth.service.url`, `AUTH_SERVICE_URL`) and, only when that call fails, `VerificadorTokenLocal` checks RS256, issuer, expiration, `email`, `type` and `active` with the public key (`AUTH_JWT_PUBLIC_KEY_LOCATION`, `AUTH_JWT_ISSUER`; no key refuses every token). No circuit breaker, 3-second timeouts. `@PodeLer` and `@PodeEscrever` mirror `@CanRead` and `@CanWrite`; the controllers carry `@PodeEscrever` on the class. `/actuator/health` is public and every other path outside `/api/**` is denied. `AutorizacaoIntegrationTest` holds the matrix of `docs/security/roles.md` and fails on a new `/api` route without `@PreAuthorize` or without a row there. `FiltroJwt` is not a bean (Boot would register it as a servlet filter too), and `UserDetailsServiceAutoConfiguration` is excluded. API tests import `TokensDeTeste` (the token is the user's name: `viewer`, `user`, `manager`, `admin`, `sem-papel`). In KDoc, never write `/api/**`: Kotlin nests block comments, so the `/*` opens one
- **Image**: `ghcr.io/caiocv18/vortex-alerting-service`, built and published by `images.yml` like the other two; the launcher still runs it as a jar

#### Authorization Service (Quarkus 3.40 - Java 27)
- **Pattern**: RESTful microservice with reactive programming
- **Location**: `backend/vortex-authorization-service/`
- **Key Packages**:
  - `resource/`: JAX-RS REST endpoints for authentication
  - `service/`: Authentication business logic
  - `entity/`: User, Role, Token entities with Panache
  - `dto/`: Authentication request/response objects
  - `security/`: JWT service and password handling
  - `event/`: Event-driven authentication logging
  - `config/`: Messaging and security configuration
- **Database password**: the base line (the `prod` profile of the published image) reads `${POSTGRES_DB_PASSWORD}` with no default. Quarkus does not fail on the unset variable (the datasource password is optional, so the expression becomes "no password"): PostgreSQL refuses the connection, and a server that accepts it without a password gets through Flyway and is stopped right after by `config/DatasourcePasswordValidator` (a `StartupEvent` observer), which refuses an empty or weak one (the app's rule) whenever none of `dev`, `leve` or `test` is active, so `kafka` or `rabbitmq` alone are checked too; those three profiles keep their local password. The `auth-backend` service of `docker-compose.auth.yml` runs with `QUARKUS_PROFILE=leve` by default for that reason (`${QUARKUS_PROFILE:-leve}`; `leve,kafka` publishes the auth events to `vortex-user-events`, and dropping `leve` from the list brings the password check back)
- **Refresh tokens** ([ADR 0022](docs/adr/0022-refresh-token-rotation-and-reuse-detection.md)): every `POST /api/auth/refresh` rotates the token inside its family, which is the session (`family_id`, also the events' `sessionId`). A rotated token used more than 10 s later (`auth.jwt.refresh-token-reuse-tolerance`) revokes the family. Never test `revoked` on a single row: one revoked row ends the family, because a renewal that commits during the revocation adds a row the `UPDATE` did not see (`RefreshToken.findValidToken`). The refusal must commit (`dontRollbackOn`), and only a refusal is a 401: the front ends the session on it and keeps it on anything else. Only the SHA-256 is stored; the token itself goes to the response and nowhere else. The race and `V7` are proven in `RefreshTokenPostgresTest`, on a Testcontainers PostgreSQL (`PostgresTestProfile`), which fails without Docker
- **Row lock of `auth.users`**: `User` is `@DynamicUpdate` for its lock, not for speed. PostgreSQL picks the lock of an `UPDATE` with a `BEFORE` trigger from the columns in the `SET`, changed or not. With all of them there, `email` and `username` (unique) ask for the strongest lock, which conflicts with the one that the foreign key of the login's refresh token has just taken: simultaneous logins of one account deadlocked, and one got a 500. `ConcurrentLoginPostgresTest` guards it; H2 has neither the trigger nor those locks
- **No e-mail address in the log or in a trace**, which go to Grafana Cloud in the demo: log `user.id`, never `user.email` nor the payload of an event (it also carries the IP and the browser). `EmailService` logs nothing, and its caller logs a failure without the address, which mail servers repeat in the refusal. `logServerErrorDetail=false` on the datasource drops PostgreSQL's `Key (email)=(...) already exists` from the exception, and `quarkus.otel.instrument.rest=false` keeps the exception of a request off its span, because the one of a malformed body repeats what the parser read (an address, a password). A test that reaches a new log line opens a `CapturedLog` and checks `linesWithAnAddress()`, as the ones of `AuthService` and `EventPublisher`, `LogWithoutEmailTest` and `DuplicateAccountPostgresTest` do
- **Testing**: 42 focused tests for registration flow with JaCoCo coverage
- **Test heap**: Quarkus prepares every `QuarkusTestProfile` before the first test and never lets go of them, so each one costs about 100 MB of live heap (460 MB with three, 578 MB with four, 754 MB with six, which is what there is now). `test.jvm.args` in the pom gives the test JVM 1 GB, and a seventh profile needs more; at 512 MB it spent 73% of its time in the collector and CI hit its time limit, with no failed test in the log
- **Quality Assurance**: Maven plugin with automated coverage reporting

### Frontend Architecture

#### Main Application (Vue.js 3.5 + Vuetify 4 + Vite 8 + TypeScript)
- **Pattern**: Component-based with centralized state management
- **Location**: `frontend/vortex-application-service/`
- **Key Directories**:
  - `views/`: Page-level components (Dashboard, Products, Reports)
  - `components/`: Reusable UI components with Vuetify
  - `stores/`: Pinia state management (auth, products, movements)
  - `api/generated/`: Auto-generated API clients from OpenAPI
  - `router/`: Vue Router with authentication guards
  - `utils/`: Authentication callback handling

#### Authorization Frontend (React 19 + Tailwind 4 + Vite 8 + TypeScript)
- **Pattern**: SPA with context-based state management
- **Location**: `frontend/vortex-authorization-service/`
- **Key Directories**:
  - `pages/`: Authentication pages (Login, Register, Reset)
  - `components/`: Reusable form components
  - `contexts/`: React Context for authentication state
  - `services/`: API integration with auth backend
  - `types/`: TypeScript type definitions

### Messaging Integration
- **Factory Pattern**: `MessageBrokerFactory` abstracts messaging systems
- **Services**: Separate producer/consumer services for each messaging system
- **Topics**: 
  - `vortex.movimento.estoque` - Inventory movements
  - `vortex.produto.events` - Product events
  - `vortex.alertas.estoque` - Stock alerts
- **Authentication events** (channel `user-events` of the authorization service): on by default in the `kafka` profile (topic `vortex-user-events`) and in `rabbitmq` (exchange `vortex.user.events`, routing key `user.auth.auth`: bind by `user.auth.*`); `AUTH_EVENT_ENABLED=false` turns them off, and without the broker a sign-in still works. A connector ignores an attribute that it does not know without a warning, and the in-memory one of the tests accepts any name, so `routing-key` instead of `default-routing-key` left the key empty unnoticed. `RabbitProfileUserEventsTest` therefore runs on a real RabbitMQ

### Configuration Management
- **Profile-Based**: Environment-specific configuration files
- **Key Files**:
  - `application.properties` - Base configuration (H2, `spring.flyway.enabled=false`, cache off: `SPRING_CACHE_TYPE=redis` turns it on, and with Redis down everything goes to the database)
  - `application-dev.properties` - Development environment
  - `application-prd.properties` - Production environment (Oracle)
  - `application-postgres.properties` - PostgreSQL datasource, composed with others (`dev,postgres` in the WSL, `cloud,leve,postgres,sqs` on the EC2)
  - `application-cloud.properties` - Public demo hardening, no datasource keys (always together with `postgres`, which comes after it)
  - `application-kafka.properties` - Kafka configuration
  - `application-rabbitmq.properties` - RabbitMQ configuration
- **Profile order**: the last active profile wins a shared key, so `postgres` goes after `dev` (`postgres,dev` points at H2 with Flyway on, and the boot fails on a circular dependency between `flyway` and `entityManagerFactory`). `PostgresProfilePropertiesTest` fails when `dev` sets a datasource, JPA, `sql.init`, cache or H2 key that `postgres` does not override

## API Structure

### Main Application Service (Port 8080)
- **Base URL**: `http://localhost:8080/api`
- **Documentation**: `http://localhost:8080/swagger-ui.html` (every profile except `cloud`)
- **OpenAPI Spec**: `docs/application/openapi-backend.json`, the input of `npm run generate-api`, is a snapshot of `/v3/api-docs` checked by `OpenApiContractTest`. Both sides go through `OpenApiSnapshot.normalizar` (test sources): the `/api` base path moves from the paths into `servers` (the client's `BASE_PATH`), the port is pinned to 8080, only the inventory API stays (tipos-produto, produtos, movimentos, relatorios; queues, `/api/test` and health are dropped with the schemas and tags only they used), and keys are sorted. The operationIds the client uses live in the controllers' `@Operation(operationId = ...)`. Never edit the snapshot by hand: on a contract change the test fails and writes `target/openapi-actual.json` (uploaded by CI as the `openapi-actual` artifact); after reviewing it, copy it over the snapshot or run `./mvnw test -Dtest=OpenApiContractTest -Dopenapi.snapshot.update=true`, then regenerate the client

#### Key Endpoints
- **Products**: `/api/produtos` - Full CRUD operations; the list is paged (below)
- **Product Types**: `/api/tipos-produto` - Category management; the list stays a plain JSON array
- **Movements**: `/api/movimentos` - Inventory transactions; the list is paged (below), and each movement carries the read-only `produtoDescricao`
- **Weekly forecasts**: `POST /api/previsoes/lote` stores up to 1,000 forecasts in one transaction, `{"previsoes": [{"produtoId", "semana" (a Monday), "quantidadePrevista", "limiteInferior", "limiteSuperior", "modelo", "geradoEm" (an instant written with its offset, never a number)}]}`, and answers `204`; product, week and model identify a forecast, so sending a batch again updates it. An unknown product is `404` and nothing is stored. `semana` stays within five years of today and `geradoEm` between five years ago and tomorrow, because PostgreSQL stores fewer dates than Java. Spring MVC reads and validates a body before `@PreAuthorize`, so a batch is bounded for any token: `LimiteDoLoteAdvice` answers `413` above 1 MB, the list stops at item 1,001, and `ValidadorDoLote` checks the size, then the items, and stops at the item that reaches 20 errors (a `@Valid` on the list would collect about 7,000 from a 3 KB body). The controller's `@InitBinder` installs it and has to stay a public method under the class's `@CanWrite`: that is what answers 403 to a `VIEWER` before the validation. Quantities take `@CabeNaColuna` instead of `@Digits`, which lets `1e2147483647` through (PostgreSQL would store 0). `GET /api/previsoes?produtoId=&semanas=` answers a `PagedModel` in week order, from the current week on (`semanas` from 1 to 52). Not in the OpenAPI snapshot, because the front does not use it, and the MCP tool `prever_demanda` is still the moving average

#### Paged lists (`GET /api/produtos`, `GET /api/movimentos`)
- **Parameters**: `page` (from 0), `size` (default 20; above 100 it is served as 100), `sort` (`property,asc|desc`, repeatable), `q` (substring, case-insensitive; blank or missing means no filter). Movements also take `tipo` (`ENTRADA` or `SAIDA`; missing means both)
- **Filters**: on products `q` matches `descricao`; on movements it matches the product's `descricao`. `%` and `_` in `q` are plain text
- **Default order**: products `descricao,asc`; movements `dataMovimento,desc`
- **Response**: Spring Data's `PagedModel` (`spring.data.web.pageable.serialization-mode=via-dto`): `{"content": [...], "page": {"size": 20, "number": 0, "totalElements": 42, "totalPages": 3}}`
- **Errors**: an unknown `tipo`, a `sort` on a property the entity lacks or a `q` with a NUL character answers `400` with `errorCode` `INVALID_PARAMETER` (`GlobalExceptionHandler`); a page past the end is `200` with an empty `content`
- Example: `GET /api/movimentos?q=notebook&tipo=SAIDA&page=0&size=10&sort=dataMovimento,desc`
- **Reports**: `/api/relatorios/*` - Business intelligence
- **Health**: `/health` - Application health check
- **Queue Monitoring**: `/api/queue` - Message broker status

### Authorization Service (Port 8081)
- **Base URL**: `http://localhost:8081/api/auth`
- **Documentation**: `http://localhost:8081/q/swagger-ui`
- **Health**: `http://localhost:8081/q/health`

#### Authentication Endpoints
- **Login**: `POST /api/auth/login` - User authentication
- **Register**: `POST /api/auth/register` - User registration
- **Logout**: `POST /api/auth/logout` - User logout
- **Refresh**: `POST /api/auth/refresh` - Token refresh
- **Password Reset**: `POST /api/auth/forgot-password` - Password recovery
- **Reset Password**: `POST /api/auth/reset-password` - Password reset

### Frontend API Integration
- **Auto-Generated**: API clients generated from OpenAPI spec
- **Command**: `npm run generate-api` - Regenerate after backend changes
- **Location**: `src/api/generated/` - TypeScript definitions and clients

## Development Workflow

### Local Development
1. **Main Backend**: Spring Boot on port 8080 with H2 database (or PostgreSQL with `SPRING_PROFILES_ACTIVE=dev,postgres` and `VORTEX_DB_URL`, `VORTEX_DB_USERNAME`, `VORTEX_DB_PASSWORD`; the password has no default, so the boot stops without it)
2. **Auth Backend**: Quarkus on port 8081 with PostgreSQL 18 (`vortex-auth-db`, port 5432, volume `vortex-auth-db-data-pg18`)
3. **Main Frontend**: Vue.js on port 5173 (Vite dev server in dev mode, nginx `vortex-static` in light mode)
4. **Auth Frontend**: React on port 3001 (same split)
5. **Database Console**: `http://localhost:8080/h2-console` (dev environment)

### Production Deployment
1. **Backend Services**: Dockerized with Oracle (main) and PostgreSQL (auth)
2. **Frontend Applications**: Optimized builds served via Nginx
3. **Databases**: Oracle Database Free 23ai on port 1521 (service `FREEPDB1`, image `gvenzl/oracle-free`), PostgreSQL on port 5432
4. **Load Balancing**: Nginx reverse proxy for all services

### Testing Strategy
- **Unit Tests**: 
  - JUnit 5 for Spring Boot backend
  - Quarkus Test for authorization service (42 focused tests for registration flow)
  - Vitest for Vue.js frontend
  - Vitest for React auth frontend
- **Integration Tests**: 
  - Spring Boot Test with H2 database
  - Testcontainers PostgreSQL 18 (`postgres:18.7-alpine`, one container per test JVM in `PostgresContainerSupport`) for the `postgres` profile; it needs Docker and fails without it, never skips. It feeds the container through `VORTEX_DB_*`, not `@ServiceConnection`, so the profile's own driver and placeholders are what the test exercises
  - REST Assured for Quarkus service
  - Jakarta Bean Validation tests for DTO validation
- **E2E Tests**: Playwright covering complete user workflows, on every pull request that changes one of the two fronts or their backends (`e2e.yml`)
- **API Testing**: Dedicated script `scripts/test-queue-endpoint.sh`
- **Code Coverage**: 
  - JaCoCo plugin integrated with Maven (jacoco-maven-plugin 0.8.16) in both backends
  - Quality gates: both backends 100% line and branch coverage (`jacoco.line.minimum` and `jacoco.branch.minimum`); both fronts 100% lines, branches, functions and statements (`coverage.thresholds` in the auth front's `vite.config.ts` and the main front's `vitest.config.ts`, over every file of `src/` but the entry point, type declarations, test helpers and, in the main front, the generated client: the same exclusions as the Sonar settings), so `npx vitest run --coverage` fails below it; the CloudFront Function `infra/terraform/site/spa-rewrite.js` 100% through `node --test` with the `--test-coverage-*` floors (job `sonar-site`). Its test evaluates the file with `node:vm` under its real path, because the cloudfront-js-2.0 runtime has no modules; V8's native branch count does not see the untaken side of an `if` without `else`, so each case still needs its own assertion
  - Reports in HTML, XML, and CSV formats
  - Auth reports in `coverage-reports/auth-registration/` (local output of the scripts, ignored by git); main app reports in `backend/vortex-application-service/target/site/jacoco/`
- **CI**: GitHub Actions, one workflow per service (see Code Coverage & Quality Assurance)
- **Specialized Test Scripts**: 
  - `./scripts/run-auth-registration-tests.sh` - Focused on account creation flow (42 tests)
  - `./scripts/run-auth-password-recovery-tests.sh` - Focused on password recovery flow (56 tests)
  - Multiple execution modes: unit, integration, security, validation, coverage, watch, CI
  - Automatic JaCoCo integration via `--coverage` and `--ci` flags

## Key Development Notes

### Message Broker Integration
- Multiple messaging systems supported simultaneously
- Message broker selection via configuration profiles
- Factory pattern enables runtime switching between messaging systems

### Database Configuration
- **Development**: H2 in-memory database for rapid iteration
- **Cloud**: PostgreSQL through the `postgres` profile, in its own database `vortex` on the same instance as the auth service (Flyway never creates the database; on the EC2 `infra/cloud/initdb/10-databases.sh` does, on an empty volume). The EC2 will run `SPRING_PROFILES_ACTIVE=cloud,leve,postgres,sqs` from `infra/cloud/compose.yml`, which sets the variables, with the secrets that `infra/cloud/render-env.sh` reads from Parameter Store (it has not run there yet). It needs a strong `JWT_SECRET`, a strong `VORTEX_DB_PASSWORD` (no default; a weak one fails the boot), `VORTEX_DB_URL`, `VORTEX_DB_USERNAME`, `VORTEX_SNS_TOPICO_EVENTOS` (no default), and `VORTEX_CLOUD_CORS_ORIGINS` only if a browser calls the API from another origin. A non-empty list must also hold the demo's own public `https://` origin: behind the TLS-terminating nginx the backend sees `http` and treats the page's own writes as cross-origin (`server.forward-headers-strategy` is not set yet)
- **Production (Docker stack)**: Oracle with persistent storage and advanced features
- **Migrations**: 
  - Authorization service: Flyway, files in `src/main/resources/db/migration/`
  - Main application on H2: Hibernate `create-drop` plus `import.sql`; Flyway is off in the base profile
  - Main application on PostgreSQL: Flyway `db/migration/postgres/V1__create_inventory_schema.sql` (schema) and `V2__seed_demo_data.sql` (the `import.sql` demo data, applied once on a new database), `V3__create_reposicao.sql`, `V4__create_operacao_processada.sql`, `V5__create_movimento_idempotente.sql`, `V6__create_previsao_semanal.sql` (forecasts go with their product, `ON DELETE CASCADE`, which `@OnDelete` repeats on H2) and `V7__create_chat_views.sql` (the three views of the stock chat; changing the type of a column they use means dropping and creating the view), then Hibernate `validate`. Never move the seed to an `afterMigrate` callback: it would run on every boot and bring back seeded movements the demo deleted without their stock effect. `afterMigrate__grant_chat_views.sql` is the one callback, and it may be one because it only repeats a `GRANT`: the role it serves is created outside Flyway, so a versioned migration could run before the role exists and never again. To restart the demo from scratch, recreate the database. The seed's `setval` only moves a sequence forward (backwards would reissue ids already used). `spring.jpa.defer-datasource-initialization=false` there, or `validate` may run before the tables exist. A model change needs a new `V<n>__*.sql`; `validate` checks tables, columns and types, never CHECK, UNIQUE or foreign keys
  - SQL files: SonarCloud does not analyze `.sql` (`sonar.plsql.file.suffixes` matches no file, ADR 0010); review them by hand

### Type Safety
- **Backend**: 
  - Strong typing with Java 27 (both services)
  - Bean validation annotations
  - OpenAPI 3.0 specification
- **Frontend**: 
  - TypeScript with auto-generated API clients
  - Vue.js 3 with Composition API
  - React 19 with hooks and strict typing
- **API Contract**: OpenAPI specification ensures consistency across services

### Launcher Script Features
- **Run modes**: `--modo leve` (default) runs both backends as jars (Spring Boot extracted to `target/leve/`, Quarkus `quarkus-run.jar`) with one JVM flag set defined at the top of `start-vortex.sh` (`-XX:+UseSerialGC -Xss512k -XX:ReservedCodeCacheSize=64m -XX:MaxMetaspaceSize=192m`, `-Xmx320m` app, `-Xmx224m` auth, `MALLOC_ARENA_MAX=2`) and serves both `dist/` folders from one nginx (`infra/docker/docker-compose.leve.yml`, container `vortex-static`, ports 5173 and 3001, no `/api/` proxy). Measured: about 650 MB for the whole system (617–633 MB idle, 664 MB after signing in and opening the four main pages). `--modo dev` keeps hot reload with capped child JVMs.
- **Incremental builds (light mode)**: content stamps in `target/.vortex-build` and `dist/.vortex-build`; one build at a time, before any JVM starts. `.env.local` (theme) is rewritten only when its content changes.
- **AOT cache (light mode, JDK 27)**: trained once per build/flags/profiles (`target/leve/app.aot`, `target/quarkus-app/app.aot`), validated once with `-XX:AOTMode=on`, then used in auto mode. Startup: Spring 11.6 s to 5.8 s, Quarkus 4.7 s to 2.8 s. Never train both services at once (the training JVM forks a second JVM to assemble the cache, ~1.4 GB together for the Spring one).
- **Process control**: pid files in `logs/` for every process the launcher starts (JVMs, Maven wrappers, Vite servers, AOT training runs), written as `PID starttime boot_id` (field 22 of `/proc/PID/stat` and the kernel boot id). A pid is signalled only if it is still the same process (same start time, same boot, expected command line), so a PID reused after the distro restarts is never touched; legacy pid files holding only a PID are dropped without a signal. Stop sends TERM, waits up to 15 s, then KILL. Compose stacks go down without `-v` (with neutral `JWT_SECRET`, `ORACLE_PASSWORD` and `ORACLE_APP_USER_PASSWORD`, since the prd compose files require them even for `down`). No broad `pkill` patterns.
- **AOT cache validation**: the cache is deleted only when the log shows the JVM rejected it (`Unable to use AOT cache.`); any other death during the `-XX:AOTMode=on` run keeps the cache and shows the real error.
- **Auth JWT keys**: before any build, the launcher makes sure `backend/vortex-authorization-service/src/main/resources/jwt/{privateKey,publicKey}.pem` exist (gitignored): it checks a full pair matches, moves a pair left in `META-INF/resources` (served as static files), derives a missing public key, or generates RSA 2048 with `openssl`. It never overwrites a key, and it stops on the pair exposed in the git history in July 2025 ([docs/security/exposed-keys.md](docs/security/exposed-keys.md)): the auth service refuses to start with that pair too, and the app and the alerting service treat its public key as unreadable. The main backend gets `AUTH_JWT_PUBLIC_KEY_LOCATION` (and `AUTH_JWT_ISSUER`) in light and dev mode; the prd compose files mount the public key read-only at `/app/keys/auth-public-key.pem`.
- **prd secrets and wiring**: every prd compose file passes `JWT_SECRET`, `ORACLE_PASSWORD` (SYS and SYSTEM) and `ORACLE_APP_USER_PASSWORD` (`vortex_user`) as `${VAR:?...}`, with no defaults. Before touching anything, the launcher rejects a missing or weak secret (same rules as `SecurityConfigurationValidator`) and a missing or weak Oracle password (the backend's datasource rule, in `scripts/lib/oracle-passwords.sh`, shared with `infra/scripts/start-oracle.sh`), reporting every problem at once. The Oracle image applies both passwords only on the first start of the volume. The `down` calls (`compose_for_down`, `stop-infra.sh`) pass neutral values, since nothing is created. `application-prd.properties` has no `ORACLE_DB_PASSWORD` default either, so the boot stops in `DatasourcePasswordCheck` without it. The prd backend joins `vortex-rabbitmq-network` and gets `RABBITMQ_*` for `-m rabbitmq`. The launcher fails fast when the `vortex-app` container exits during startup. Oracle has `mem_limit: 3g` (Oracle Free caps only SGA+PGA at 2 GB).
- **Auth PostgreSQL 18 volume**: `vortex-auth-db-data-pg18`. The old `docker_auth-db-data` holds a PostgreSQL 17 cluster the 18 image refuses; it is never deleted. `scripts/migrar-auth-db-pg18.sh` copies its data over (pg_dump from a temporary PG 17 on a copy of the old volume, single-transaction restore).
- **Launcher tests**: `bash scripts/test-start-vortex.sh` (no Docker, JVM or network; sources the launcher, whose `main` runs only when executed).
- **Demo stack tests** (`infra/cloud`): `scripts/test-render-env.sh` needs no Docker and runs in the `launcher` check. `scripts/test-cloud-stack.sh` starts the whole stack with a stand-in SNS and SQS, checks it through the gateway and removes it: about 2 GB of memory and 4 to 9 minutes, not in CI. Run it whenever a tag, a limit, a route or a role of `infra/cloud` changes.
- **Ports**: `scripts/check-ports.sh --auto-kill` at startup checks 3001, 5173, 8080, 8081, 9092 and 5432, only listeners, skips container-published ports, TERM before KILL.
- **Logging**: Centralized logs in `/logs/` directory (`backend.log`, `auth-backend.log`, `build-*.log`, `aot-train-*.log`, `startup-times.log`)
- **Health Checks**: Validates service startup and readiness (`/health` and `/q/health`). The main backend has Actuator since ADR 0009, exposing only `/actuator/health` (no details, no discovery page); keep it that way, because the local security chain ends in `anyRequest().permitAll()`.
- **Docker**: waits up to 60 s for the engine (it starts with the WSL distro boot); Compose v2 everywhere. All containers are named `vortex-*`, and `stop_all_services` (run before every start and by `--stop`) stops and removes every container whose name contains `vortex`. The observability containers are named `otel-lgtm` and `otelcol` on purpose so they survive that.
- **Observability (ADR 0009)**: `VORTEX_OTEL_ENABLED=true` (only `true` or `false`; the auth fails to boot on anything else) turns on the OTLP export of both backends to `VORTEX_OTEL_ENDPOINT` (default `http://localhost:4318`, HTTP), for the backends that run on the host (`-e dev`); with `-e prd` the main backend runs in a container that gets neither variable. `infra/docker/docker-compose.observabilidade.yml` runs `grafana/otel-lgtm` (Grafana on 3030, ~1.4 GB) behind `otelcol` (`otel/opentelemetry-collector-contrib`, config in `infra/observability/otelcol.yaml`, ADR 0012), which holds 4317 and 4318 on the loopback, so the backends reach it with the default endpoint; its own counters on 8888 show what was accepted and sent per exporter. Grafana Cloud is a second exporter only through the override `docker-compose.observabilidade.grafana-cloud.yml` with `--env-file infra/observability/.env` (git-ignored; `:?` stops Compose on an empty value, because the collector accepts an empty basic auth user or token), guide in `docs/observability/`. Keep the exporter type `otlp_http` (`otlphttp` is a deprecated alias since 0.166), and name new containers there without "vortex". The `AuthServiceClient` must keep its context-propagating executor: `supplyAsync` without it splits the trace. Dashboards, the seven-day SLO of the two reports and the burn rate rules are files under `infra/observability/grafana` (ADR 0014), mounted into `otel-lgtm` file by file: never mount over `provisioning/dashboards` or `provisioning/datasources` whole (it hides the image's data sources). Grafana interpolates `$VAR` in those files, which is how the contact point gets `VORTEX_ALERT_WEBHOOK_URL`; it left `$A`, `$labels` and `$values` alone on 2026-12-10. A rule annotation `__dashboardUid__` needs `__panelId__` too, or Grafana exits at boot. The rules read the `le="300"` bucket that `management.metrics.distribution.slo.http.server.requests` creates (guarded by `HttpServerRequestsSloBucketsTest`); `noDataState` and `execErrState` stay `OK`, because the demo sleeps.
- **WSL caveat**: the distro (and every JVM and container in it) shuts down when its last terminal closes.

### Helm chart
- **What** ([ADR 0023](docs/adr/0023-helm-chart-for-the-light-mode.md)): `charts/vortex` installs the light mode in a local or study cluster. `./scripts/k8s-smoke.sh` proves it in a throwaway kind cluster: four to eight minutes, about 2 GB, no other build running, not in CI
- **What the smoke sees**: the chart, and the front ends, which it builds from the working tree. The back ends come from GHCR by the tag in `appVersion`, so a change in their configuration reaches it only when that tag moves to a published commit. The chart has its own copy of the PostgreSQL tag and settings of `docker-compose.auth.yml`: change both together

### Authentication Flow
1. **User Access**: User visits main application (`http://localhost:5173`)
2. **Auth Check**: Router guard checks for valid JWT token
3. **Redirect**: If unauthenticated, redirects to auth frontend (`http://localhost:3001`)
4. **Login**: User authenticates via React auth interface
5. **Token Exchange**: Auth service returns JWT + refresh token
6. **Callback**: Redirects back to main app with authentication data
7. **Session**: Main app stores tokens and allows access to protected routes

### Data pipeline (`data/`)
- **What**: Apache Beam (Python 3.12, `apache-beam[gcp]==2.78.0`, uv) from NDJSON events to BigQuery, across an ingestion and an analytics project ([ADR 0008](docs/adr/0008-data-pipeline-on-google-cloud-with-pseudonymization.md)); infrastructure in `infra/terraform/gcp/data`, usage in `data/README.md`
- **Schemas**: `data/schemas/*.json` are the single source: the tests check every output row against them and Terraform reads them as the table schemas. A new column goes there, in the parser or the curate allowlist, and in a view only if analysts may read it
- **Personal data**: only the raw layer holds it. The curated record comes from allowlists (`MOVEMENT_COLUMNS`, `USER_EVENT_COLUMNS`, `ATTRIBUTE_ALLOWLIST`), so a field the producer adds never reaches it by default; token ids (`SECRET_FIELDS`) are dropped while parsing, at any depth. `test_no_personal_data_reaches_a_curated_table` scans the curated output for every name, e-mail, IP, user agent and session of the fixtures
- **Policy tag** (ADR 0008, amendment of 2026-11-24): `data/policy_tags.json` lists the raw columns that carry the tag `pii`, read by Terraform (`policy_tags.tf`, `bigquery.tf`) and by `sandbox.sh prove`. A new raw column with personal data starts its schema description with "Personal data" and goes into that list, or a test fails; a new open-text column goes there too, and into that test. Only `operator_member` has Fine-Grained Reader; `prove` shows the tag through `pipeline-launcher`, which the dataset lets read, so a 403 without the tag and the column in its message counts as a failure. Never set or remove a tag in the console
- **HMAC key**: `data/.env` (git-ignored), written by `data/scripts/generate-hmac-key.sh`, which never prints it and refuses to replace it; read in `DoFn.setup`, never as a pipeline option (Dataflow shows options in its console): the option `--hmac_secret` carries only the name of the Secret Manager version. A new key changes every pseudonym
- **BigQuery writes**: always `WRITE_APPEND` and `CREATE_NEVER`, never `WRITE_TRUNCATE`, `bq load --replace` or `CREATE OR REPLACE` (they drop column policy tags). Dataset grants only through `google_bigquery_dataset_access` with basic roles; `google_bigquery_dataset_iam_*` drops the authorized dataset of `vortex_curated`. View SQL lives inline in Terraform, not in `.sql` files (SonarCloud analyzes no `.sql`, ADR 0010)
- **Dataflow infrastructure** (ADR 0008, amendment of 2026-11-25): `network.tf`, `dataflow.tf` and `dataflow_iam.tf` of `infra/terraform/gcp/data`. The folder enforces `compute.skipDefaultNetworkCreation` and the Compute API depends on it; the network has no firewall rule. Soft delete and versioning stay off on the landing and temporary buckets (personal data in clear). The secret `vortex-hmac-key` holds `data/.env`, added by the operator with `gcloud secrets versions add`: never create its version in Terraform (the key would sit in the state)
- **Dataflow job** (ADR 0008, second amendment of 2026-11-25): `data/scripts/dataflow.sh` (`upload`, `run`, `verify`, `views`, `clean`). `run` submits one paid job and never resubmits: a new submission appends again and the four loads are not atomic. Its exit trap cancels a job that outlived the launcher, waits for a terminal state, reads the job with `describe --full` and only then empties the temporary bucket (`--full` reads the staged `pipeline.pb`). What limits the workers is `--num_workers=1`; with autoscaling off the service ignores `--max_num_workers`. A missing permission goes one by one into the submitter's custom role, never `dataflow.admin`
- **Credentials**: the organization forbids service account keys; the operator's ADC impersonates `pipeline-launcher` and `analyst-reader` (Token Creator)
- **Coverage floor**: `fail_under = 100` in the four `pyproject.toml` (`data/pipeline`, `data/kill-switch`, `data/spark` and `data/common`) (lines and branches, measured on 2026-11-16); a new line ships with its test. Never lower it
- **Billing guardrails** (ADR 0008, amendment of 2026-11-23): with `billing_account` set, `infra/terraform/gcp/data` creates a US$ 5 budget on both projects (gross cost, `EXCLUDE_ALL_CREDITS`, e-mail through a Monitoring channel to `alert_email`) and a kill-switch on the ingestion project only: budget, topic `billing-budget-alerts`, function `data/kill-switch` (Python, its own uv project) that unlinks billing at `kill_switch_amount` (US$ 3), with Project Billing Manager and Browser, never `billing.admin`. Its `requirements.txt` is exported from `uv.lock`, and `data.yml` fails when they diverge, so a pull request that moves one of its two direct dependencies runs `uv lock` and `uv export --no-dev --locked --no-header --no-emit-project -o requirements.txt` there. Terraform does not see a cut (the provider keeps `billing_account` in the state, and with billing off the plan's Storage refresh fails), so linking billing back is a deliberate `gcloud billing projects link`, a decision, not a fix. The ingestion project swaps the legacy domain restriction for the managed `iam.managed.allowedPolicyMembers` (organization plus `billing-budget-alert@system.gserviceaccount.com`). The sandbox's expirations are cleared by the stack: explicit `0` on the curated partitions and the views, because the provider keeps the old value when the attribute is left out
- **Dataproc batch** (ADR 0008, amendment of 2026-12-03): `data/spark` (PySpark, its own uv project on Python 3.13, `pyspark==4.2.0`) runs on Serverless for Apache Spark runtime 4.0, standard tier, through `data/scripts/dataproc.sh` (`submit`, `verify`, `clean`); infrastructure in `dataproc.tf` and `dataproc_iam.tf`. It reads `curated_movements` without `user_key` and appends to `vortex_spark.daily_product_movements` (schema `data/schemas/spark_daily_movements.json`), one snapshot per batch tagged by `run_id`. The connector's `createDisposition=CREATE_NEVER` does not guard its direct write, so the job checks the target's schema before writing; keep that check. Only Spark SQL expressions: coverage.py does not see inside a Python UDF. Local tests need Java 17, 21 or 25 (`JAVA_HOME=~/.sdkman/candidates/java/25.0.5-tem uv run pytest`; Spark 4.2 refuses the distro's 27). From runtime 3.0 a batch runs with the submitter's credentials unless `--user-workload-authentication-type=SERVICE_ACCOUNT`, which the script passes. The project's DCU quota is 10 per region, so `submit` sets 1 GiB per core (8.4 DCU): never drop those memory properties, the default highmem shape counts 16.5. `pyspark` moves only with the runtime in `--version`; `submit` is one paid batch, never resubmitted in a loop
- **DirectRunner**: Beam 2.78 hands the pipeline to Prism, a Go runner it downloads once from the Apache Beam GitHub releases into `~/.apache_beam/cache/prism` (26 MB zip, 67 MB unpacked); CI downloads it on every run
- **Sandbox sample**: partitions expire by event date (30 days raw, 60 curated), so `sandbox.sh prove` fails on an empty `v_user_activity` (and, without billing, on the policy tag). A real sample comes from `data/scripts/seed-api.sh` (example.com users, stack with `-m kafka`) and `capture-kafka.sh` (throwaway `apache/kafka:4.4.0` container, 705 MB, since the `kafka-native` broker has no CLI) into the git-ignored `data/landing/<date>/`; `run-local.sh --rebase-to-today` shifts it to today before a reload. The test fixtures stay synthetic: they hold the lines the quarantine tests reject
- **Online Retail II warehouse** (`data/airflow/dags/retail_ingest.py`, `data/dbt/vortex_dw`): the DAG downloads UCI dataset 502 (CC BY 4.0, cited in the dbt README) into the git-ignored `data/raw/`, pinned by SHA-256, and runs `dbt build` on a local DuckDB file in `data/warehouse/`, then the Soda Core 4 contract `data/soda/checks.yml` (one dataset per contract file; Soda Core 3 caps DuckDB below 1.1) and `dbt docs generate --static` into the git-ignored `data/artifacts/`, and only then emits `retail_ouro`. Both venvs pin the same DuckDB version, or one cannot open the file the other wrote. dbt runs from `/opt/dbt-venv` in the Airflow image (dbt and Airflow conflict), installed from the hash-locked `data/dbt/requirements.txt` (`uv pip compile`, wheels only; dbt-core stays on 1.11 because 1.12 needs an sdist-only parser). DuckDB takes one writer per file and refuses readers meanwhile: every task that opens it goes in the pool `duckdb_writer` (1 slot, created by airflow-init), and the DagBag test fails on an unknown pool. The containers mount only `data/raw`, `data/warehouse`, `data/artifacts`, `data/dbt`, `data/soda`, `data/common/src`, `data/pipeline/src` and `data/pipeline/tests/fixtures`, never `data/` (its `.env` holds the HMAC key). Every task runs in the scheduler container, so a heavier dbt model may need `AIRFLOW_SCHEDULER_MEM` raised. DAG tests: `docker compose run --rm --no-deps --entrypoint "" airflow-scheduler python -m pytest /opt/airflow/tests`, and the job `data-airflow` in CI; `DagBag.get_dag` needs the metadata database, so the tests read `dag_bag.dags`. `fct_movimento` shifts dates by whole weeks to the build week (var `data_referencia`), so the gold layer changes with the build date
- **Load through the API** (`data/airflow/dags/retail_carga.py`, `data/common`): `vortex_common` (its own uv project, Python 3.12, pinned to what the image already has) sends 200 products and 8 weeks of `fct_movimento` through the API and proves one Kafka event per movement. Never key it on `vendas_semanais`: its weeks move with every build. The ledger is the schema `carga` of the DuckDB warehouse (`PENDENTE` before the POST, `ENVIADO` with the id of the 201); deleting `data/warehouse` while the API still holds the load makes the next run fail on purpose. A POST without an answer is never repeated, only looked up, and resent 90 s after it left at the earliest, because without a broker the API blocks 60 s inside the transaction (`ResultadoIncerto`, `PRAZO_COMMIT_SEGUNDOS`), and no task has retries, because five failed logins block the user. Everything that talks to the API stays in the single task `carregar`, so no token goes through XCom. `carga.py` runs in `/opt/dbt-venv` (the only Python with duckdb) and `eventos.py` in Airflow's own (the only one with confluent-kafka): neither may import the other. `duckdb` and `requests` follow `data/dbt/requirements.txt` (`tests/test_pins.py`). The user comes from `data/scripts/create-retail-loader.sh`, which writes its password to the git-ignored `data/airflow/.env`
- **Events pipeline in Airflow** (`data/airflow/dags/vortex_events.py`): `python -m vortex_pipeline` on the DirectRunner over `data/pipeline/tests/fixtures`, output in `data/artifacts/vortex-events/<run>/`, no cloud and no credential. The HMAC key is a throwaway one, born in the shell of the task: never pass the real one, or an ADC file, to the scheduler for it. Keep `append_env=False`: Prism is downloaded without a hash check, and the scheduler's environment holds the JWT secret and the login of `retail_carga`. `conferir_saida` compares the output with `EXPECTED_ROWS` and `EXPECTED_REJECTED`, so a change to the fixtures or to a rejection reason updates them with `data/pipeline/tests/test_pipeline.py`. Never name the file `vortex_pipeline.py` (`dags/` is on `sys.path` and would shadow the package). What the BigQuery phase needs is in `data/airflow/README.md`

### Documentation
- **Public docs are in English**: `README.md` and `README.pt-BR.md` mirror each other; change both in the same commit
- **Architecture**: `docs/arquitetura/` ([ADR 0011](docs/adr/0011-living-architecture-checked-in-the-pull-request.md)): C4 context and containers and two runtime flows in Mermaid, English with a `.pt-BR.md` mirror each, plus `overview.excalidraw` and its export `overview.svg`, shown in both READMEs. A change to a key path (the `key` filter of `architecture.yml`) updates the diagram it touches, in both languages, and the SVG when a box or arrow of the overview moved; when the architecture did not change, the pull request gets the label `arquitetura-sem-mudanca`
- **Decisions**: `docs/adr/`, one numbered record per decision (Status, Date, Context, Decision, Alternatives considered, Consequences, References), indexed in `docs/adr/README.md`. Never rewrite an accepted record; supersede it with a new one
- **Screenshots**: `docs/screenshots/`, light theme, page only (no browser chrome), taken with a throwaway account
- **History**: `docs/archive/` keeps the early prompts, chats and reports as written, in Portuguese; link to it only as history
- **License**: Apache-2.0 (`LICENSE`), also declared in the main app's pom and in the OpenAPI `info`
- **Test credentials**: never in docs. Do not add a password hash or a real password in plain text under `src/main/resources`: SonarCloud's automatic analysis has reported both as blocker secrets (`secrets:S8215` for bcrypt hashes; `secrets:S6703` and `java:S6437` for a database password). The authorization service's sample password survives only in `SimpleAuthServiceTest`, as request data in a validation test; the test-only `src/test/resources/import.sql` seeds the `USER` and `ADMIN` roles and no users

### Code Coverage & Quality Assurance

#### JaCoCo Integration
- **Plugin Version**: jacoco-maven-plugin 0.8.16 (`jacoco.version` in both poms; Spring Boot's BOM does not manage it)
- **Quality Gates**:
  - Auth: minimum 100% line and branch coverage (`BUNDLE`), set by the `jacoco.line.minimum` and `jacoco.branch.minimum` properties (60% and 50% until 2026-12-02); a new line ships with its test. The plugin's agent (plain JUnit tests) and quarkus-jacoco (`@QuarkusTest`) both write `target/jacoco-quarkus.exec` at JVM exit, so the agent keeps `append`; the `clean-jacoco-data` execution of maven-clean-plugin deletes that file in `process-test-classes`, so every run starts from zero and `./mvnw verify` without `clean` proves a gap or the gate, even with `-Dtest=` (quarkus-jacoco deletes it only when a `@QuarkusTest` runs, so until 2026-12-07 a run of plain JUnit tests alone inherited the previous run's coverage)
  - Main app: minimum 100% line and branch coverage (`BUNDLE`), set by the `jacoco.line.minimum` and `jacoco.branch.minimum` properties since 2026-12-03 (the line floor went 31%, 43%, 44%, 47% and 51% between 2026-11-09 and 2026-11-19; there was no branch rule before). A new line ships with its test; never lower a floor to make a build pass. The agent appends to `target/jacoco.exec`, so the `clean-jacoco-data` execution of maven-clean-plugin (version managed by the Boot parent) deletes that file in `process-test-classes`, as in the auth service and, since the same change, in the alerting service: `./mvnw verify` without `clean` measures only its own run (until 2026-12-15 it inherited the previous run's coverage, and the gate passed without the only test of a branch). A `-Dtest=` subset therefore fails the gate; use `./mvnw test -Dtest=` for one
- **Report Formats**: HTML (visual), XML (CI/CD), CSV (data analysis)
- **Location**: `coverage-reports/auth-registration/` and `coverage-reports/auth-password-recovery/` (auth scripts; local only, ignored by git, while CI keeps its reports as workflow artifacts); `target/site/jacoco/` (main app, `report` bound to the `test` phase, `check` to `verify`)
- **Agent wiring (main app)**: the empty `<argLine/>` property plus `@{argLine}` in the surefire config lets `prepare-agent` add the JaCoCo agent; keep `@{argLine}` when touching the surefire flags, or `jacoco.exec` is never written and `jacoco:check` silently skips

#### CI (GitHub Actions)
- **Workflows**: one file per service in `.github/workflows/`, each with a `changes` job and a build job named after the workflow:

  | Workflow | Build job runs when these change | What the build job does |
  |---|---|---|
  | `app-service.yml` | `backend/vortex-application-service/**` | Temurin 27, `./mvnw -B -ntp verify` (Testcontainers uses the runner's Docker), guard on `target/jacoco.exec`, coverage summary, `app-service-reports` artifact |
  | `auth-service.yml` | `backend/vortex-authorization-service/**` | Temurin 27, `./mvnw -B -ntp verify`, guard on `target/jacoco-quarkus.exec`, line and branch summary, `auth-service-reports` artifact (H2 and every Dev Service off in `%test`, test-only keys in `src/test/resources/jwt-test`; only the tests that start a container, like the `*PostgresTest` ones, use the runner's Docker) |
  | `alerting-service.yml` | `backend/vortex-alerting-service/**` | Temurin 27, `./mvnw -B -ntp verify` (ktlint, embedded Kafka, Testcontainers PostgreSQL, JaCoCo 100%), guard on `target/jacoco.exec`, coverage summary, `alerting-service-reports` artifact with `ktlint.xml` |
  | `front-app.yml` | `frontend/vortex-application-service/**` | Node 26, `npm ci --ignore-scripts`, `npx eslint .` (never `npm run lint`, which has `--fix`), `npm run type-check`, `npx vitest run`, `npm run build-only` |
  | `front-auth.yml` | `frontend/vortex-authorization-service/**` | Node 26, `npm ci --ignore-scripts`, `npm run lint` (`--max-warnings 0`), `npm run type-check`, `npx vitest run`, `npx vite build` |
  | `e2e.yml` | both fronts, `backend/vortex-application-service/**`, `backend/vortex-authorization-service/**`, `infra/docker/docker-compose.leve.yml` or `infra/docker/nginx/**` | The Playwright suite of the main front (`npm run test:e2e`, Chromium only) against the real stack, built from the commit: `postgres:18.7-alpine` as a service, an RSA pair generated in `$RUNNER_TEMP`, the two backends as jars on the runner (`leve` for the auth, `dev,leve` for the app; the images are built by `images.yml`), the two fronts in the light mode's nginx. Two retries, but a test that needed one fails the run (`failOnFlakyTests`). `playwright-report` artifact whether the suite passes or fails, `e2e-service-logs` on failure. Keep `globalTimeout` (12 minutes, `playwright.config.ts`) below the step's 15: Playwright writes the report only when it ends the run itself, and the step limit kills the shell without telling it. A spec of the password reset would put its token in `e2e-service-logs` (the `leve` mailer logs the e-mail, nginx logs the path), so silence both first. Never add Firefox or WebKit here: each browser spends one wrong password per attempt, and the auth service blocks the address after five in 15 minutes |
  | `launcher.yml` | any `*.sh` or `scripts/**` | `shellcheck --severity=error` and `bash -n` on every tracked `*.sh` except the generated `src/api/generated/git_push.sh` (the `mvnw` wrappers are not linted), a check that each of those is mode 100755 in git, then `bash scripts/test-start-vortex.sh`, `bash scripts/test-maven-tree-to-snapshot.sh` and `bash scripts/test-render-env.sh` |
  | `sonar.yml` | always (no `changes` job) | SonarCloud CI-based analysis ([ADR 0010](docs/adr/0010-sonarcloud-ci-based-analysis.md)): `sonar-java-app`, `sonar-kotlin-alerting` and `sonar-java-auth` (`./mvnw -B -ntp verify dependency:copy-dependencies`; the Kotlin job also uploads `ktlint.xml`, read through `sonar.kotlin.ktlint.reportPaths`), `sonar-front-app` and `sonar-front-auth` (`npx vitest run --coverage`, lcov), `sonar-data` (`pytest`, `coverage.xml`) and `sonar-site` (`node --test` on the CloudFront Function, lcov, 100% floors) upload artifacts; `sonar-scan` downloads them, runs `npm ci --ignore-scripts` in both fronts for the tsconfig presets and scans with `SONAR_TOKEN` and full history. Settings in `sonar-project.properties` (`.sonarcloud.properties` is gone: CI ignores it) |
  | `data.yml` | `data/**` or `infra/terraform/gcp/data/bigquery.tf` (a test reads the SQL of its views) | uv 0.13.8 and Python 3.12 (`astral-sh/setup-uv`), `uv sync --locked`, `ruff check` and `ruff format --check`, `pytest` with branch coverage and the floor in `fail_under` of `data/pipeline/pyproject.toml` (unit tests plus an end-to-end DirectRunner run over `tests/fixtures/`); the same steps for `data/kill-switch`, plus a check that its `requirements.txt` matches `uv export`, and for `data/spark` (Python 3.13 through a step-level `UV_PYTHON`, since setup-uv exports `UV_PYTHON=3.12` to the whole job, tests with `JAVA_HOME="$JAVA_HOME_25_X64"`, a machine variable of the runner image, not of the `env` context) and `data/common` (from the sources, without installing the project). A second build job, `data-airflow`, runs in parallel when `data/airflow`, `data/common`, `data/pipeline/src`, `data/pipeline/tests/fixtures`, `data/dbt`, `data/soda` or the workflow change: Ruff with `data/airflow/ruff.toml` (the `AIR` rules included; the binary comes from the lock of `data/common`), then `data/airflow/tests` on the hash-locked packages of the image, in virtualenvs at the paths of the image. The tests bring their own SQLite (`tests/conftest.py`) and run `hello` and `vortex_events` with `dag.test()`. It does not build the image |
  | `terraform.yml` | `infra/terraform/**` or what the stacks read from outside it (`infra/cloud/user-data.sh`, `data/schemas/**`, `data/policy_tags.json`, `data/kill-switch/**`) or `scripts/check-terraform.sh` | `scripts/check-terraform.sh`, the same by hand: `fmt`, `validate` (every folder with a `backend.tf`, lock file read-only), `test` (mocked providers), `lint` (tflint 0.66.0 with the AWS and Google rulesets) and `checkov` 3.4.5, from release binaries pinned by SHA-256 in the script. No cloud credential: the script hides the ones of the machine. Both scanners read `infra/terraform/scan.tfvars`, which turns on what is off by default, because they skip a resource whose count is zero: a new variable that turns resources on needs a line there. An exception is `#checkov:skip=<id>:<reason>` inside the resource. Trivy was tried beside them and left out: with every resource on, it caught no planted defect that checkov missed. checkov does not see a queue or bucket policy open to everyone, `allUsers` on a secret or on Cloud Run, `allAuthenticatedUsers` on a dataset or 443 open to the world: the `.tftest.hcl` files refuse the ones of the demo and the site, and the review has to see the rest |
  | `architecture.yml` | always, on `pull_request` only (also `labeled` and `unlabeled`) | `changes` filters `key` and `docs` from the API, no checkout; `architecture` fails when a key path changed without `docs/arquitetura/**` or `docs/adr/**` and without the label `arquitetura-sem-mudanca` ([ADR 0011](docs/adr/0011-living-architecture-checked-in-the-pull-request.md)). Never skipped, so it always reports; fails closed when `changes` breaks |
  | `security.yml` | always (no `changes` job); `dependency-review` on `pull_request` only | [ADR 0020](docs/adr/0020-secret-and-dependency-review-in-pull-requests.md): `dependency-review` asks GitHub's dependency graph what the pull request adds and fails on a high or critical advisory of a runtime dependency (one that `docs/security/alert-triage.md` dismisses goes into `allow-ghsas`, with the reason, only when it blocks). In Maven it sees only a version written in the pom: a dependency without one, a new Spring Boot parent and the jars of the Quarkus BOM pass, and only what runs after the merge points them out: Trivy (`images.yml`, never failing) and the Dependabot alerts on the submitted tree (`dependency-submission.yml`). `gitleaks` 8.30.1, from its release tarball, SHA-256 pinned, reads every commit behind `HEAD`, never `--all`, with `--no-renames --text` (without them a key that only moved, or one that a `.gitattributes` calls binary, passes), and fails on a shallow clone or a `git log` error, which gitleaks alone reports as "no leaks found". A false positive goes into `.gitleaksignore` by fingerprint, with the reason above it (`gitleaks:allow` comments are off); the fingerprint names the commit, so that pull request goes in with a merge commit, never a squash. `.gitleaks.toml` frees only the private key of `jwt-test`; the tool's default rules also skip some paths, `package-lock.json` and SVG among them |
  | `dependency-submission.yml` | every push to `master` and by hand, never on `pull_request` | Puts the resolved Maven tree of the three back ends into the dependency graph ([ADR 0005](docs/adr/0005-master-ruleset-dependabot-and-immutable-releases.md), amendment of 2026-12-28). `tree` (one job per service, `contents: read`): `maven-dependency-plugin:3.11.0:tree -DoutputType=json`, uploaded as an artifact. `submit` (`contents: write`: no Maven, no checkout, no third-party action): fetches `scripts/maven-tree-to-snapshot.sh` of the same commit through the API, converts each tree and posts one snapshot per service. On `master` only the answer `SUCCESS` passes: `ACCEPTED` means that GitHub kept the snapshot without updating the graph, which is normal only on another branch. The manifest has the path of the pom, so it takes the place of GitHub's own reading of that file, and the build plugins and BOMs leave the graph. Keep the correlators and the detector name of the script: GitHub merges the snapshots of one detector and keeps each until another with the same correlator replaces it, so a renamed one leaves the old tree in the graph. Re-run only the newest run |

  Each workflow also triggers its build job when its own file changes. `npx vitest run` states the single run instead of relying on `CI=true` (the `test:unit` and `test` scripts call plain `vitest`, which watches outside CI). `--ignore-scripts` keeps dependency lifecycle scripts out of CI; only `@openapitools/openapi-generator-cli` (for `generate-api`) and the macOS-only `fsevents` declare one, and SonarCloud flags `npm ci` without it (`githubactions:S6505`).
- **Executable bit**: the docs run every script as `./scripts/name.sh`. Editing a script from Windows (through `\\wsl.localhost`) rewrites the file as 0644; restore it with `chmod +x` before `git add`, or the `launcher` check fails
- **Check names**: `app-service`, `alerting-service`, `auth-service`, `front-app`, `front-auth`, `e2e`, `launcher`, `data`, `data-airflow`, `terraform`, `architecture`, `dependency-review` and `gitleaks`, plus one `changes` per workflow that filters paths. Ten checks share the name `changes`, so a ruleset must require only the build jobs. Which of them the ruleset requires is not written here: read it from GitHub (see Governance)
- **Coverage badge**: the `coverage-badge` job of `app-service.yml` runs only after a green build of a push to `master`. It sums the instructions of `jacoco.csv` from the `app-service-reports` artifact, draws `app-service/coverage.svg` in the shell (truncated to a tenth, shields.io colours) and pushes it with `app-service/source-sha` to the orphan `badges` branch. With `submit` of `dependency-submission.yml`, it is one of the two jobs with `contents: write`, so it runs no third-party action: only `actions/*` and its own shell may ever see that token. Before writing, it compares `source-sha` with its commit and skips when the badge already belongs to a newer one. The badge counts instructions (C0), not lines. It reports `skipped` on pull requests and must never be a required check; a ruleset must not protect the `badges` branch
- **Images**: `images.yml` publishes `ghcr.io/caiocv18/vortex-application-service`, `ghcr.io/caiocv18/vortex-authorization-service` and `ghcr.io/caiocv18/vortex-alerting-service` for `linux/amd64` and `linux/arm64` ([ADR 0004](docs/adr/0004-multi-arch-images-on-ghcr.md)), signed since [ADR 0019](docs/adr/0019-signed-images-with-sbom-and-provenance.md). Jobs:
  - `package-auth`: Maven for the Quarkus app with `contents: read` and no Maven cache; `target/quarkus-app` goes to the image jobs as an artifact
  - `build`: pull requests only; the three images on both platforms, no push
  - `publish`: `master` (push, Monday schedule, manual run) and `vX.Y.Z` tags, with `packages: write`; tags `edge`, `sha-<short>` (pushes that get their own run), `X.Y.Z`, `X.Y` and `latest`
  - `smoke-arm64`: the app image with `SPRING_PROFILES_ACTIVE=dev,leve` on `ubuntu-24.04-arm` until `/health` answers
  - `scan`: Trivy 0.76.2 from its release tarball, SHA-256 pinned, on the arm64 image, SARIF only, with `packages: read`
  - `upload-sarif`: `security-events: write` only, categories `trivy-app`, `trivy-auth` and `trivy-alerting`
  - `sbom`: the same Trivy, `packages: read`, lists the published arm64 image as CycloneDX. It has no Trivy cache, unlike `scan`, because `attest` signs the file
  - `attest`: `id-token: write`, `attestations: write` and `packages: write`; `actions/attest` for the provenance and for the SBOM, `cosign` 3.1.7 (release binary, SHA-256 pinned) for the signature, then `cosign verify`, `cosign verify-attestation` and `gh attestation verify` with the exact identity `images.yml@<ref>`. The tags are not signed: an older signed image under `edge` still verifies, unless the commit is checked too (`SECURITY.md`). Whatever runs there can sign as the workflow: no checkout, no build code, no third-party action but `docker/login-action`. The three uploads stay in sequence, because GHCR keeps them in one index under the tag `sha256-<digest>`. Renaming `images.yml` changes the identity, here and in `SECURITY.md`

  The app's and the alerting service's build stages are `FROM --platform=$BUILDPLATFORM` and no runtime stage has a `RUN`, so no QEMU is needed; a `RUN` in a runtime stage breaks the arm64 build. No job uses the Actions cache for the image (no `cache: maven`, no `type=gha`): every job of a `master` run can write that cache, so it would let Maven plugins or Trivy reach a published image. Concurrency is one group per ref, cancelling only on pull requests: a running publish is never cancelled and a newer run replaces only a waiting one, so `edge` never races; do not switch it to the per-commit groups of the other workflows, and re-run only the newest `master` run (a re-run keeps its old commit and moves `edge` back). The first two packages came out public on the first publish (2026-11-14), with no manual step (expect the same of the alerting one), and a public package cannot become private again. The workflow is not a required check, so it may use `paths` in `on:`, and it must stay out of the ruleset. To bump Trivy, verify the new tarball with `cosign verify-blob` (command in ADR 0004) before changing `TRIVY_VERSION` and `TRIVY_SHA256`; to bump `cosign`, run the two commands of ADR 0019 before changing `COSIGN_VERSION` and `COSIGN_SHA256`. Digests reach `run:` blocks only through `env:`
- **Triggers** (every workflow with a `changes` job, except `architecture.yml`): `pull_request` and `push` to `master`, never `paths` in `on:` (a required check whose workflow never starts stays pending forever). The `changes` job runs `dorny/paths-filter` and the build job runs only when its folder or its own workflow file changed
- **Fail closed**: a skipped job reports success, so the build job's `if:` also runs it when `changes` did not succeed
- **Outputs (backends)**: the job summary table reads the report total (last `<counter>` of each type in `jacoco.xml`, the same number the gate compares; summing `jacoco.csv` double-counts lines shared with anonymous classes) and the floors from the pom properties; the reports artifact keeps the JaCoCo site and the surefire reports (plus the failsafe reports for the auth service) for 14 days
- **Local lint**: `actionlint` for the workflow files (it runs `shellcheck` on every `run:` block), `shellcheck --severity=error` for the scripts and `./scripts/check-terraform.sh` for the Terraform stacks
- **Conventions for new workflows**: third-party actions pinned by commit SHA with the version in a comment, `permissions: {}` at the top and minimal permissions per job, no build code on the host of a job that holds a write token (build in a read-only job and pass an artifact, or inside BuildKit), no third-party action at all in a job with `contents: write`, `shell: bash` (pipefail), action `path` inputs written from the repo root (`defaults.run.working-directory` applies to `run` steps only), concurrency per PR and per commit on `master` (`images.yml` and `dependency-submission.yml` group by ref instead, so their runs go one at a time; `architecture.yml` has none: a required check that also runs on `labeled` must let its newest run finish, or the pull request stays blocked with every check green)
- **Maven cache**: the seven Maven jobs (`app-service`, `alerting-service`, `auth-service`, `sonar-java-app`, `sonar-kotlin-alerting`, `sonar-java-auth` and `e2e`) use `actions/cache` on `~/.m2/repository` with a key per module and job (`maven-<os>-<app|alerting|auth>-<verify|sonar>-<pom hash>`; `e2e` packages two modules and has `maven-<os>-e2e-<hash of both poms>`) and prefix `restore-keys`, never setup-java's `cache: maven`: that one keys on the exact pom hash, so every pom change started from an empty repository and Maven Central answered 429 (six failed jobs on 2026-12-02 and 03). `images.yml` stays without a Maven cache (above), and so does `dependency-submission.yml`, which downloads only poms and the plugin with the jars it needs to run (799 poms and 51 jars for the app, 26 MB on 2026-12-28)
- **Maven Central mirror**: `repo.maven.apache.org` answers 429 to the runners for minutes, longer than Maven's own four tries, and the cache does not help when a pom brings something new (80 failed jobs between 2026-11-07 and 2026-12-21). Each backend fetches everything from Google's mirror (`https://maven-central.storage-download.googleapis.com/maven2`) through two files, so CI, the Docker builds, CodeQL and the launcher all get it: `.mvn/wrapper/maven-wrapper.properties` has the Maven distribution, which the wrapper checks against `distributionSha256Sum`, and `.mvn/maven.config` has `-Dmaven.repo.central` for plugins and dependencies (Maven 3.10 or later). The repository id stays `central`, so the caches stay valid. The mirror is not an official Google product, its checksums come from the same host, and it syncs a few times a day: an artifact published hours ago may answer 404. Keep the `.wgetrc` retries: they apply to the mirror too

#### Governance
- **Ruleset `master-protection`** ([ADR 0005](docs/adr/0005-master-ruleset-dependabot-and-immutable-releases.md)): default branch, no bypass actor, the owner included. Rules: `deletion`, `non_fast_forward`, `required_signatures`, `pull_request` (0 approvals; merge methods `merge` and `squash`, and rebase merging is off in the repository settings because rebased commits lose signature verification) and `required_status_checks` (GitHub Actions jobs from integration 15368, plus `SonarCloud Code Analysis` from integration 12526), not strict. The list of required checks lives only in the ruleset (the copy that was here missed `data` and `architecture`); read it with `gh api repos/caiocv18/vortex/rules/branches/master --jq '[.[] | .parameters.required_status_checks? // empty] | flatten | .[].context'`
- **Changing the ruleset**: get the id from `gh api repos/caiocv18/vortex/rulesets`, then `PUT repos/caiocv18/vortex/rulesets/<id>` with the whole rule list (a PUT replaces it). Renaming a required job means updating the ruleset in the same change, or every pull request blocks. Never require a check that can stay pending (`changes`, `coverage-badge`, any job of `images.yml` or `dependency-submission.yml`, CodeQL), and never protect the `badges` branch
- **CodeQL**: default setup for `actions`, `java-kotlin` and `javascript-typescript`, with `build-mode: none` for Java. Java 27 is not on CodeQL's supported list (2.27.4 covers 7 to 26), so the Java results are provisional. Not a required check, and no `code_scanning` rule in the ruleset yet
- **Dependabot**: `.github/dependabot.yml`, eight ecosystems (`maven`, `npm`, `uv`, `pip`, `github-actions`, `docker`, `docker-compose`, `terraform`), monthly, minor and patch grouped per ecosystem, each major alone, 7-day cooldown. An open group pull request holds back the rest of its ecosystem, so resolve the monthly batch in its first days, and a major that cannot merge yet goes into `ignore` with a review date (now 2027-03-01: TypeScript 7, Quarkus 4, PostgreSQL 19 and springdoc 3.2.1). A merge that changes this file starts a full run at once. Pull requests for images are born with `arquitetura-sem-mudanca`; take the label off when you add a commit that does change the architecture. Commit prefixes: `build(deps)` for runtime dependencies, images and providers, `build(deps-dev)` for npm devDependencies and Maven test-scope dependencies and plugins, `ci` for the actions. Alerts and automated security fixes are on in the repository settings and skip the schedule and the cooldown, but only for what the dependency graph sees. In Maven that is the resolved tree that `dependency-submission.yml` sends after each merge, so the jars that the Spring Boot parent and the Quarkus BOM bring in raise alerts too; the fix is still the parent or BOM update, or a pin in the pom. The build plugins are not in that tree: the monthly updates move them, but no alert covers them. A new folder with a Dockerfile or a Compose file goes into the `docker` or `docker-compose` list, which read only the folders named there; a new Terraform root module under `infra/terraform/` or `infra/terraform/gcp/` is picked up by the globs (a glob does not descend, so a deeper folder needs a line of its own). `apache-beam` stays out of the `uv` group and `pyspark` is ignored: each is pinned to one exact version (the runtime's). A Beam bump also runs `uv lock --upgrade-package pillow --upgrade-package orjson` and updates `data/airflow/constraint-overrides.txt`, then `data/scripts/lock-airflow.sh` compiles the hash-locked `data/airflow/requirements.txt` again; the `pip` entry ignores everything, because only that script moves those versions. Dependabot does not see the BuildKit digest, the Trivy version and SHA-256 and the `cosign` version and SHA-256 in `images.yml`, nor the gitleaks version and SHA-256 in `security.yml` (ADR 0020 says how to check a new one), nor the `maven-dependency-plugin` version in `dependency-submission.yml`, nor the PostgreSQL image under `services` in `e2e.yml` (move it with `docker-compose.auth.yml`), nor the tools pinned in `scripts/check-terraform.sh` (its header says how to check each): those are bumped by hand
- **Security alerts**: every code scanning and Dependabot alert is fixed, dismissed with a reason or, while the fix waits for a new base image, left open with the risk accepted and a review date, and every outcome is recorded in [docs/security/alert-triage.md](docs/security/alert-triage.md). Never dismiss an alert that file leaves open. A dismissal never happens while the alert still has an open instance on `master` for a reason other than the one written there. Pins that exist only to close alerts, and when to drop them:
  - app `pom.xml`: the `snappy-java` and `lz4-java` entries in `<dependencyManagement>` (Kafka 4.4.0, managed by Boot 4.2.1, still brings the vulnerable versions). The `amqp-client` pin is gone since Boot 4.2.0, which manages the fixed 5.37.1 itself; its property is now `rabbitmq-client.version` (the old `rabbit-amqp-client.version` is silently ignored). Check `./mvnw dependency:tree -Dincludes=com.rabbitmq:amqp-client,org.xerial.snappy:snappy-java,at.yawk.lz4:lz4-java` after every parent bump
  - auth `pom.xml`: the `amqp-client` entry in `<dependencyManagement>` (the Quarkus platform 3.40.2.1 brings 5.35.0). Drop it when the platform brings 5.36.1 or later: `./mvnw dependency:tree -Dincludes=com.rabbitmq:amqp-client`. The other vulnerable library of that platform, `opentelemetry-api` 1.62.0, has no pin, because the platform's SDK does not start with the fixed one: `config/TracestateLimit` keeps the long header away from it instead, and goes when the platform brings 1.67.0 or later. The test suite runs with the SDK off, so a change of any OpenTelemetry version needs a run of the packaged service with `VORTEX_OTEL_ENABLED=true`
  - `overrides` in both `package.json` files: the keys are version ranges (`"minimatch@>=7.0.0 <11.0.8"`), so they only touch the vulnerable range and leave older majors alone. Drop each one when every parent declares the fixed version; `npm ls <name> --all` shows who still needs it
- **Version**: one version for every module, now `0.1.1`: both `pom.xml`, both `package.json` and their lockfiles (the root and `packages[""]`), `data/pipeline/pyproject.toml` with `__version__` in `src/vortex_pipeline/__init__.py` `data/kill-switch/pyproject.toml`, `data/spark/pyproject.toml` with `__version__` in `src/vortex_spark/__init__.py` and `data/common/pyproject.toml` with `__version__` in `src/vortex_common/__init__.py` (and `uv lock` in the four after the bump), `.version(...)` in `OpenApiConfig.java`, `mp.openapi.extensions.smallrye.info.version` in the auth `application.properties`, `docs/application/openapi-backend.json`, the header of `src/api/generated/*.ts`, `version` in `charts/vortex/Chart.yaml` (not its `appVersion`, the `sha-` tag of the back end images) and `sonar.projectVersion` in `sonar-project.properties` (SonarCloud's new code is "previous version", so it restarts at each bump)
- **SonarCloud** ([ADR 0010](docs/adr/0010-sonarcloud-ci-based-analysis.md)): CI-based analysis only; automatic analysis must stay off in the project (Administration, Analysis Method), or the scan fails. Gate *Sonar way*: coverage on new code of at least 80% applies to every pull request with 20 or more new lines. `SONAR_TOKEN` is a personal token of the owner, valid for one year, stored in both the Actions and the Dependabot secrets (Dependabot pull requests do not see the Actions secrets); renew it in both before it expires. Pull requests from forks fail the scan. A new module that produces coverage needs its report path in `sonar-project.properties` and its upload in `sonar.yml`; a new test folder outside `src/test`, `e2e/` and `__tests__/` needs its glob in both `sonar.test.inclusions` and `sonar.exclusions`. A new binary type (image, font) needs its glob in `sonar.exclusions`, or the analysis warns about file encoding. No file is analyzed as PL/SQL (ADR 0010, amendment): every `.sql` is PostgreSQL but the Oracle GRANTs script, and a new Oracle script would need its own suffix in `sonar.plsql.file.suffixes`
- **Release** (immutable releases are on: a published release's tag and assets never change, and the tag name can never be reused, even after deleting the release; the title and notes stay editable):
  1. bump the version everywhere listed above in a pull request and merge it
  2. in the distro: `git switch master && git pull --ff-only`, `git tag -s -m "vX.Y.Z" vX.Y.Z <merge sha>` and `git tag -v vX.Y.Z`
  3. push the tag; `images.yml` publishes `X.Y.Z`, `X.Y` and `latest`, signed as `images.yml@refs/tags/vX.Y.Z`, and publishes the `sha-<short>` of that commit again, with the same identity
  4. `gh release create vX.Y.Z --repo caiocv18/vortex --verify-tag --title vX.Y.Z --notes-file <notes> --generate-notes`, with the notes in English (they come before the generated list)
  5. `gh release view vX.Y.Z --repo caiocv18/vortex --json isImmutable` and `gh release verify vX.Y.Z --repo caiocv18/vortex`

#### Coverage Commands
```bash
# Generate coverage report via specialized script (Registration)
./scripts/run-auth-registration-tests.sh --coverage

# Generate coverage report via specialized script (Password Recovery)
./scripts/run-auth-password-recovery-tests.sh --coverage

# CI mode with coverage and reports  
./scripts/run-auth-registration-tests.sh --ci
./scripts/run-auth-password-recovery-tests.sh --ci

# Manual Maven execution
cd backend/vortex-authorization-service && ./mvnw test jacoco:report
cd backend/vortex-application-service && ./mvnw verify   # report + gate

# View HTML reports
open coverage-reports/auth-registration/index.html
open coverage-reports/auth-password-recovery/index.html
```

#### Coverage Configuration
- **Exclusions**: auth excludes only the main class (`VortexAuthorizationApplication`, also in `sonar.coverage.exclusions`, since Sonar counts a class missing from `jacoco.xml` as uncovered) and test utilities; the main app excludes only its main class (`BackendApplication`, in the pom and in `sonar.coverage.exclusions`). Lombok (1.18.48) marks the code it generates with `@lombok.Generated` by default, and JaCoCo filters it, so no `lombok.config` is needed for that
- **Integration**: Automatic with test execution via Maven lifecycle
- **CI/CD Ready**: XML format for continuous integration pipelines
- **Quality Control**: Build fails if coverage thresholds not met

## Troubleshooting

### Common Issues

#### Flyway Migration Problems
**Problema**: `FlywayValidateException: Detected applied migration not resolved locally`

**Causa**: Uma migração foi aplicada ao banco anteriormente mas o arquivo de migração foi removido ou modificado.

**Soluções**:
1. **Para desenvolvimento**: Desabilitar validação do Flyway
   ```properties
   # Em application.properties
   %dev.quarkus.flyway.validate-on-migrate=false
   ```

2. **Para produção**: Executar Flyway repair ou recriar banco
   ```bash
   # Recrear banco PostgreSQL (desenvolvimento)
   docker stop vortex-auth-db && docker rm vortex-auth-db
   cd infra/docker && docker compose -f docker-compose.auth.yml up -d auth-db
   ```

3. **Criar migração faltante**: Se uma migração específica está faltando
   ```sql
   -- Exemplo: V4__Fix_missing_migration_history.sql
   -- No changes needed - this is just to satisfy Flyway validation
   SELECT 1;
   ```

#### Authorization Service Startup Issues
**Sintomas**: Serviço não inicia, erro de conexão com banco

**Verificações**:
1. PostgreSQL está rodando: `docker ps | grep vortex-auth-db`
2. Banco está acessível: `docker exec vortex-auth-db pg_isready -U vortex_auth`
3. Flyway migrations aplicadas: Verificar logs para erros de migração
4. Porta 8081 livre: `lsof -i :8081`

**Comandos úteis**:
```bash
# Verificar health do serviço
curl http://localhost:8081/q/health

# Logs do banco PostgreSQL
docker logs vortex-auth-db -f

# Iniciar apenas serviço de autorização
cd backend/vortex-authorization-service && ./mvnw quarkus:dev
```