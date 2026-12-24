# 13. Stock alerts in a separate Kotlin service

- **Status:** Accepted
- **Date:** 2026-12-08

## Context

The application service already publishes every stock movement to `vortex.movimento.estoque`
(`MovimentoEstoqueEventDTO`, with `estoqueAnterior` and `estoqueAtual`), but nothing outside the service
consumes it. Its own stock alert is a fixed threshold inside the producer.

Facts that shaped the decision, as of 2026-12-08:

- `MovimentoEstoqueService` publishes three alerts with fixed limits (0, 5 and 10), and
  `EventosNegocioHandler` checks the same fixed limits again and only logs. `Produto` has no minimum stock
  field, and no product event ever reaches the broker.
- The app's `JacksonJsonSerializer` writes a `__TypeId__` header with the app's own Java class name, which
  a consumer in another code base cannot load.
- Spring Boot 4.1.2 manages Kotlin 2.3.21, which emits bytecode up to Java 25 only, and its parent passes
  `jvmTarget=${java.version}` (27 here) to `kotlin-maven-plugin`: the build fails with
  `Unknown -jvm-target value: 27`. Kotlin 2.5.0 accepts 27, but sits outside the range of
  `jackson-module-kotlin` 3.1 (Kotlin 2.1 to 2.3) and of the Kotlin versions SonarCloud fully supports.
  start.spring.io also answers a Kotlin project for Java 27 with `java.version=25`.
- JaCoCo 0.8.16 supports Java 27 and filters the bytecode Kotlin generates for `!!`, safe calls, `when`
  and default arguments. The stable detekt (1.23.8) is built against Kotlin 2.0.21 and has only a
  community Maven plugin.
- The other backends build with Maven, cache by prefix, retry the wrapper download with a `.wgetrc` and
  gate at 100% of lines and branches.

## Decision

- **A new service, `backend/vortex-alerting-service`, in Kotlin with Spring Boot 4.1.2**, on port 8082.
  It consumes `vortex.movimento.estoque` with its own consumer group (`vortex-alerting-group`), keeps a
  minimum stock rule per product in its own database and serves `/api/regras` and `/api/alertas`.
- **An alert fires when a movement crosses a threshold downwards**: below the product's minimum (from
  `estoqueAnterior >= minimum` to `0 < estoqueAtual < minimum`) or out of stock (from above zero to zero or
  below). A product already below its minimum does not raise a new alert on each sale. A product without a
  rule uses `alerting.quantidade-minima-padrao` (10, the app's low threshold).
- **Exactly once per movement on an at-least-once broker:** the movement id goes into
  `movimento_processado` in the same transaction as the alert, with manual acknowledgement. A redelivery
  is a no-op. A payload that cannot become a movement is logged and acknowledged; a database failure is
  not acknowledged and is retried.
- **The value is read as a String** and parsed with the service's own `JsonMapper` (Jackson 3 with
  `jackson-module-kotlin`), so the `__TypeId__` header and `trusted.packages` play no part. Unknown fields
  are ignored, so the app can add fields freely.
- **Kotlin 2.3.21 from Boot's BOM, bytecode for Java 25, running on Temurin 27.** The target is set in the
  `kotlin-maven-plugin` configuration (`kotlin.jvm.target`), because the parent's plugin configuration
  beats the `kotlin.compiler.jvmTarget` property. It moves to 27 with the Kotlin that Boot manages.
- **One Flyway schema for H2 and PostgreSQL** (`ddl-auto=validate` everywhere), so the H2 runs of dev and
  leve exercise the migration that the `postgres` profile applies to its own database `vortex_alertas`.
- **Maven, ktlint and the same gate as the app:** `kotlin-maven-plugin` with the `spring`, `jpa` and
  `all-open` compiler plugins, ktlint (gantsign plugin) in the verify with a checkstyle report that
  SonarCloud imports, JaCoCo at 100% of lines and branches, MockK for unit tests, an embedded KRaft broker
  and Testcontainers PostgreSQL 18.6 for integration tests. Entities are plain classes, not data classes.
- **CI and launcher:** `alerting-service.yml` follows `app-service.yml`, and `sonar.yml` gets a
  `sonar-kotlin-alerting` job. The launcher starts the service in the dev environment with `-m kafka`
  only, so the light mode without messaging stays at about 650 MB.

## Alternatives considered

- **Kotlin inside the application service.** Mixed Java and Kotlin in one module, under the app's coverage
  gate, with no new domain of its own. Rejected: the point is a service that owns a decision.
- **A `estoqueMinimo` field on `Produto`.** Needs a migration, DTO, front and a product event that the app
  does not publish today, and turns the new service into a pure consumer. Rejected for now.
- **Kotlin 2.5.0 with target 27.** Same target as the rest of the repository, but needs Jackson 3.4 over
  the BOM and an analyzer SonarCloud does not guarantee. Rejected until Boot manages it.
- **Gradle Kotlin DSL.** Idiomatic for Kotlin, but a second build tool with its own CI cache and Sonar
  setup, for one module. Rejected.
- **detekt next to ktlint.** Its stable release predates the Kotlin in use. Left out; ktlint and the
  SonarCloud Kotlin rules cover style and smells.
- **Consume RabbitMQ too.** Parity with the app's broker switch, at twice the consumer code and tests.
  Rejected: the service starts and serves the API without Kafka.

## Consequences

- The fixed alert inside the application service still runs. A later pull request removes it and
  `EventosNegocioHandler`'s alert logging, leaving this service as the only owner of stock alerts.
- The API has no authentication yet. It runs only on the developer's machine; the JWT check of the other
  services comes with the container image, together with the image on GHCR and `alerting-service` as a
  required check of the master ruleset.
- The alert is stored and queried, not published: `vortex.alertas.estoque` keeps the app's alerts only.
- Two languages in the backends now: a Kotlin bump follows the parent, and `kotlin.jvm.target` must move
  with it.

## Amendment (2026-12-10): the API takes the auth service's token, and the image is on GHCR

- **Authentication as in the application service.** `/api/regras` and `/api/alertas` need the authorization
  service's access token. `ValidadorTokenAuth` calls `POST /api/auth/validate-token`, so a logout, a deactivated
  user or a role change applies on the next request; when the call fails it checks the token locally with the
  RS256 public key (`auth.jwt.public-key-location`, `AUTH_JWT_PUBLIC_KEY_LOCATION`), and with no key every token
  is refused. Reads are open to VIEWER, USER, MANAGER and ADMIN, writes (define or remove a rule, acknowledge an
  alert) to USER, MANAGER and ADMIN: the same lists as the application service, with no role hierarchy
  (ADR 0002). The matrix is in `docs/security/roles.md`.
- **Alternative considered:** a local-only check through Spring's resource server, with no call to the
  authorization service. Less code and no network dependency, but a logout or a role change would only apply
  when the token expires (15 minutes). Rejected for the same semantics as the application service.
- **No circuit breaker.** The local fallback stands in for resilience4j: a refused connection fails at once,
  and a hung authorization service costs at most the 3-second timeouts per request.
- **Image:** `images.yml` builds `backend/vortex-alerting-service/Dockerfile` on pull requests and publishes
  `ghcr.io/caiocv18/vortex-alerting-service` from `master` and release tags, for `linux/amd64` and
  `linux/arm64`, scanned by Trivy (category `trivy-alerting`), as ADR 0004 does for the other two. Maven runs
  inside BuildKit, so no build code runs on the host that holds the `packages: write` token. Like the other
  packages, it is public from the first publish and cannot become private again.
- **Required check:** `alerting-service` was already in the master ruleset's required checks when this
  amendment was written.

## Amendment (2026-12-22): a logout does not reach an access token already issued

- The amendment of 2026-12-10 says that a logout applies on the next request. It does not. The
  `validate-token` endpoint checks the signature, the issuer, the expiry and that the user exists and is
  active, and answers with the roles of the database. A deactivated user and a role change do apply on the
  next request; a logout only revokes the refresh token, so an access token issued before it keeps working
  until it expires, 15 minutes after it was issued, plus the 60 seconds of clock skew that the check
  tolerates. This holds for the application service too, which makes the same call.
- The choice between the two checks does not change: a check by signature alone would also delay the
  deactivated user and the role change.
- Making a logout immediate would take a list of revoked tokens, or a session id that `validate-token` looks
  up. Neither is decided.

## References

- `backend/vortex-alerting-service/` (code, `pom.xml`, `Dockerfile`)
- `.github/workflows/alerting-service.yml`, `.github/workflows/sonar.yml`, `sonar-project.properties`
- `docs/arquitetura/containers.md`
- [ADR 0001](0001-ci-per-service-with-paths-filter.md), [ADR 0003](0003-postgres-with-flyway-for-the-cloud.md),
  [ADR 0009](0009-native-opentelemetry-without-an-agent.md), [ADR 0010](0010-sonarcloud-ci-based-analysis.md)
- Kotlin compiler options: https://kotlinlang.org/docs/compiler-reference.html
- Spring Boot and Kotlin: https://docs.spring.io/spring-boot/reference/features/kotlin.html
