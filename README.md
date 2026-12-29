**English** · [Português (Brasil)](README.pt-BR.md)

# Vortex

[![app-service](https://github.com/caiocv18/vortex/actions/workflows/app-service.yml/badge.svg?branch=master)](https://github.com/caiocv18/vortex/actions/workflows/app-service.yml)
[![auth-service](https://github.com/caiocv18/vortex/actions/workflows/auth-service.yml/badge.svg?branch=master)](https://github.com/caiocv18/vortex/actions/workflows/auth-service.yml)
[![front-app](https://github.com/caiocv18/vortex/actions/workflows/front-app.yml/badge.svg?branch=master)](https://github.com/caiocv18/vortex/actions/workflows/front-app.yml)
[![front-auth](https://github.com/caiocv18/vortex/actions/workflows/front-auth.yml/badge.svg?branch=master)](https://github.com/caiocv18/vortex/actions/workflows/front-auth.yml)
[![launcher](https://github.com/caiocv18/vortex/actions/workflows/launcher.yml/badge.svg?branch=master)](https://github.com/caiocv18/vortex/actions/workflows/launcher.yml)
[![data](https://github.com/caiocv18/vortex/actions/workflows/data.yml/badge.svg?branch=master)](https://github.com/caiocv18/vortex/actions/workflows/data.yml)
[![app-service coverage](https://raw.githubusercontent.com/caiocv18/vortex/badges/app-service/coverage.svg)](https://github.com/caiocv18/vortex/actions/workflows/app-service.yml)

Vortex is an inventory control system built as the capstone project (TCC) of a PUCRS graduate program in full-stack development. It registers product types, products and stock movements in and out, and reports products by type and profit per product. Four services split the work: a Spring Boot API for inventory, a Quarkus service for sign-up and sign-in, and one frontend for each.

The goal of this repository is to show how the system is built and checked, not only what it does: per-service CI, authorization by role with a test that encodes the matrix, database migrations, a hardened cloud profile and the decisions behind them.

**Live demo:** coming soon, on AWS.

## Screenshots

| Dashboard | Products |
|---|---|
| ![Dashboard](docs/screenshots/dashboard.png) | ![Products](docs/screenshots/products.png) |
| **Stock movements** | **Reports** |
| ![Stock movements](docs/screenshots/movements.png) | ![Reports](docs/screenshots/reports.png) |

The interface is in Portuguese.

## Architecture

![Vortex overview: the two single-page apps, the application and authorization services, their databases, the optional broker and the data pipeline into BigQuery](docs/arquitetura/overview.svg)

The architecture as code, with the C4 context and container diagrams and the sign-in and stock movement
flows, lives in [docs/arquitetura](docs/arquitetura/README.md). The `architecture` check keeps it current:
a pull request that changes a key path (Compose, Dockerfiles, Terraform, `application*.properties`,
migrations, the data pipeline) must touch it or carry the label `arquitetura-sem-mudanca`
([ADR 0011](docs/adr/0011-living-architecture-checked-in-the-pull-request.md)).

| Service | Path | Port | Stack |
|---|---|---|---|
| Application service | `backend/vortex-application-service` | 8080 | Java 27, Spring Boot 4.2, Spring Security, JPA, Flyway, springdoc, Spring AI (MCP server) |
| Authorization service | `backend/vortex-authorization-service` | 8081 | Java 27, Quarkus 3.40, Hibernate ORM with Panache, Flyway, SmallRye JWT |
| Alerting service | `backend/vortex-alerting-service` | 8082 | Kotlin 2.4 on Java 27, Spring Boot 4.2, Spring Kafka, JPA, Flyway; started with `-m kafka` ([ADR 0013](docs/adr/0013-stock-alerts-in-a-kotlin-service.md)) |
| Inventory app | `frontend/vortex-application-service` | 5173 | Vue 3.5, Vuetify 4, Vite 8, TypeScript 6, client generated from OpenAPI |
| Sign-in app | `frontend/vortex-authorization-service` | 3001 | React 19, Tailwind CSS 4, Vite 8, TypeScript 6 |

The application service picks its database by profile:

| Profiles | Database | Used for |
|---|---|---|
| `dev` | H2 in memory, schema by Hibernate | local development |
| `test` (in `src/test/resources`) | H2 in memory, one database per test context | the JUnit suite |
| `dev,postgres` | PostgreSQL, schema by Flyway | a local run on PostgreSQL |
| `cloud,leve,postgres,sqs` | PostgreSQL, schema by Flyway | the public demo, with Swagger, the H2 console and the test endpoints closed |
| `prd` | Oracle Database Free in Docker | the full Docker stack |

## Running it

Requirements: Linux or WSL 2, Java 27 (Temurin), Node.js 26 and Docker Engine with Compose v2.

```bash
git clone https://github.com/caiocv18/vortex.git
cd vortex
./start-vortex.sh --modo leve -e dev -m none --no-interaction
```

This light mode runs both backends as jars with an AOT cache, serves both built frontends from one nginx and keeps the main data on H2, in about 650 MB for the whole system. Open http://localhost:3001 to create an account, then use the inventory app at http://localhost:5173. Stop everything with `./start-vortex.sh --stop`.

Other options: `--modo dev` for hot reload, `-m kafka`, `-m rabbitmq` or `-m sqs` for messaging, and `-e prd` for the Docker stack on Oracle. [README-LAUNCHER.md](README-LAUNCHER.md) (in Portuguese) covers the main options and the memory budget; `./start-vortex.sh --help` lists every flag.

On Kubernetes, the Helm chart in [charts/vortex](charts/vortex/README.md) installs the light mode, and `./scripts/k8s-smoke.sh` proves it in a throwaway kind cluster ([ADR 0023](docs/adr/0023-helm-chart-for-the-light-mode.md)).

Without the launcher, each line from the repository root, in its own terminal:

```bash
docker compose -f infra/docker/docker-compose.auth.yml up -d auth-db
cd backend/vortex-authorization-service && ./mvnw quarkus:dev
cd frontend/vortex-authorization-service && npm ci && npm run dev
cd backend/vortex-application-service && ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
cd frontend/vortex-application-service && npm ci && npm run dev
```

The authorization service signs its tokens with an RSA key pair that stays out of git. The launcher creates it; to create it by hand, run the key block of [the service's README](backend/vortex-authorization-service/README.md#chaves-rsa-do-jwt) once, from inside `backend/vortex-authorization-service`, before the first `quarkus:dev`. The `dev` profile keeps the application service on H2 with a local cache, so it needs neither Oracle nor Redis.

## Security

- Sign-up, sign-in, refresh tokens and password recovery live in the authorization service.
- The application service validates every `/api/**` token with the authorization service and authorizes by role: `VIEWER` reads, `USER` and `MANAGER` also write, `ADMIN` also monitors the queues. The full matrix and its decisions are in [docs/security/roles.md](docs/security/roles.md).
- `EndpointAuthorizationCoverageTest` fails when a handler has no rule or disagrees with the matrix, and `RoleAuthorizationIntegrationTest` proves each cell over HTTP.
- Agents read and replenish the stock through an MCP server at `/mcp`: six read-only tools and one that records a replenishment once per idempotency key, with the API's token and roles or an API key, on in `dev` and off elsewhere ([ADR 0015](docs/adr/0015-read-only-mcp-server-in-the-application-service.md), [ADR 0016](docs/adr/0016-idempotent-replenishment-and-an-api-key-for-the-mcp-server.md)).
- The `cloud` profile does not register Swagger, the H2 console or the test endpoints, denies any path outside `/api/**` and `/health`, and refuses to start with the default JWT secret.
- `master` takes changes only through pull requests that pass every required check, SonarCloud among them, with signed commits and no bypass, not even for the owner ([ADR 0005](docs/adr/0005-master-ruleset-dependabot-and-immutable-releases.md)).
- Every pull request is checked for what it brings in: `dependency-review` fails on a new runtime dependency with a high or critical advisory (in Maven, only when the pom itself writes the version), and `gitleaks` on a secret that its rules recognize in a line that any commit of the history adds, even one deleted later ([ADR 0020](docs/adr/0020-secret-and-dependency-review-in-pull-requests.md) lists what each one misses).
- CodeQL analyzes the workflows, the Java and the TypeScript. Dependabot opens security fixes as soon as an alert appears, plus grouped monthly version updates that wait seven days after each new release. Its alerts cover the npm lockfiles and the whole Maven tree of the three back ends, which a workflow resolves and sends to GitHub after each merge; the jars that the Spring Boot parent and the Quarkus BOM bring in still move with the parent or BOM update, or get pinned in the pom when the fix cannot wait.
- Every alert has a written decision in [docs/security/alert-triage.md](docs/security/alert-triage.md): fixed, dismissed with a reason (including the accepted risk of keeping tokens in browser storage) or, while the fix waits for a new base image, left open with a review date.
- Releases are immutable and their tags are signed.

## Quality

Each service has its own GitHub Actions workflow, which builds only when that service changes ([ADR 0001](docs/adr/0001-ci-per-service-with-paths-filter.md)). SonarCloud analyzes every pull request from CI, with coverage from every module ([ADR 0010](docs/adr/0010-sonarcloud-ci-based-analysis.md)).

| Workflow | What it runs |
|---|---|
| `app-service` | `./mvnw -B -ntp verify`: unit and integration tests, PostgreSQL 18 through Testcontainers, JaCoCo gates at 100% of lines and branches |
| `auth-service` | `./mvnw -B -ntp verify`: tests on H2, refresh token races and the V7 migration on PostgreSQL 18 through Testcontainers, JaCoCo gates at 100% of lines and branches |
| `alerting-service` | `./mvnw -B -ntp verify`: ktlint, tests with an embedded Kafka broker and PostgreSQL 18 through Testcontainers, JaCoCo gates at 100% of lines and branches |
| `front-app` | ESLint, `vue-tsc` type check, Vitest, production build |
| `front-auth` | ESLint, type check, Vitest, production build |
| `e2e` | The Playwright suite against the real stack, built from the commit: PostgreSQL, both back ends and both fronts. A test that passes only on a retry fails the run |
| `launcher` | ShellCheck, `bash -n` and the executable bit on every script, plus the launcher's own tests |
| `data` | uv with the locked dependencies, Ruff, and pytest with branch coverage: unit tests plus an end-to-end run of the Beam pipeline on the DirectRunner. A second job tests the Airflow DAGs on the packages of their image |
| `terraform` | `terraform fmt` and `validate` on each stack and `test` on the ones that have tests, against mocked providers and with no cloud credential, then tflint and checkov with every optional resource turned on |
| `security` | `gitleaks` over the whole history, and `dependency-review` on what a pull request adds |
| `architecture` | Fails a pull request that changes a key path without touching the architecture docs or a decision record, unless it carries the label that says nothing changed there |
| `images` | Builds the three images for amd64 and arm64; on `master` and on version tags it publishes, scans and signs them |
| `dependency-submission` | After each merge, sends the resolved Maven tree to GitHub's dependency graph |

The coverage badge counts instructions (JaCoCo C0) of the application service, so it differs from the line gate. To run the same checks locally:

```bash
cd backend/vortex-application-service && ./mvnw verify        # needs Docker for Testcontainers
cd backend/vortex-authorization-service && ./mvnw verify      # needs Docker for Testcontainers
cd backend/vortex-alerting-service && ./mvnw verify           # ktlint, embedded Kafka, Testcontainers
cd frontend/vortex-application-service && npx eslint . && npm run type-check && npx vitest run
cd frontend/vortex-authorization-service && npm run lint && npm run type-check && npx vitest run
cd data/pipeline && uv sync --locked && uv run ruff check . && uv run pytest
./scripts/check-terraform.sh                                  # tools: infra/terraform/README.md, Checks
```

## Observability

Both backends emit traces, metrics and logs with OpenTelemetry, natively in Spring Boot and Quarkus, without the Java agent ([ADR 0009](docs/adr/0009-native-opentelemetry-without-an-agent.md)). One trace follows a request from the inventory API into the authorization service, with a span for every SQL statement on both sides, and every log line sent to Loki carries its trace id. The export is off by default; to see it locally:

```bash
docker compose -f infra/docker/docker-compose.observabilidade.yml up -d
VORTEX_OTEL_ENABLED=true ./start-vortex.sh --modo leve -e dev -m none --no-interaction
```

Use the app for a moment, then open Grafana at http://localhost:3030: Explore → Tempo shows the traces, and a log line in Loki opens its trace through `trace_id`. The stack runs [grafana/otel-lgtm](https://github.com/grafana/docker-otel-lgtm) in one container behind an OpenTelemetry Collector, which holds ports 4317 and 4318 and can also send everything to Grafana Cloud ([ADR 0012](docs/adr/0012-opentelemetry-collector-in-front-with-grafana-cloud-on-demand.md)); it needs about 1.5 GB on top of the light mode. `VORTEX_OTEL_ENDPOINT` points the OTLP export (HTTP) somewhere else. How to check the collector and turn the cloud on: [docs/observability](docs/observability/README.md). Actuator exposes only `/actuator/health`, and the `cloud` profile closes `/actuator` entirely.

The traces and a k6 load test put a number on an N+1 in the reports: from 4,011 queries to 1 on a seed of 2,000 products. The measurements are in [docs/performance/n-plus-one.md](docs/performance/n-plus-one.md), and the story is in the article [The N+1 that was in my capstone project](https://medium.com/@caiocv18/the-n-1-that-was-in-my-capstone-project-0231287a85c2).

## Container images

Pushes to `master` publish the three backends to the GitHub Container Registry, for `linux/amd64` and `linux/arm64` ([ADR 0004](docs/adr/0004-multi-arch-images-on-ghcr.md)):

| Image | Service | Port |
|---|---|---|
| `ghcr.io/caiocv18/vortex-application-service` | Spring Boot inventory API | 8080 |
| `ghcr.io/caiocv18/vortex-authorization-service` | Quarkus sign-up, sign-in and tokens | 8081 |
| `ghcr.io/caiocv18/vortex-alerting-service` | Kotlin stock alerts | 8082 |

`edge` follows `master` and is rebuilt every week to pick up JRE and Alpine fixes, `sha-<commit>` marks each push that gets its own run, and each release adds `X.Y.Z`, `X.Y` and `latest`. Every image runs as a non-root user. After each publish, the arm64 application image must answer `/health` on an arm64 runner, and Trivy reports the CRITICAL and HIGH findings that already have a fix, on the arm64 variant of each image, to the repository's Security tab.

The workflow signs each image it publishes, with `cosign` and without a key, and attests its provenance and a CycloneDX SBOM of the arm64 variant ([ADR 0019](docs/adr/0019-signed-images-with-sbom-and-provenance.md)). [SECURITY.md](SECURITY.md) has the commands that check the three images, and how to report a vulnerability in private. The images published before that, releases `0.1.0` and `0.1.1` included, are not signed.

The application service runs alone on H2:

```bash
docker run --rm -p 8080:8080 -e SPRING_PROFILES_ACTIVE=dev,leve ghcr.io/caiocv18/vortex-application-service:edge
curl http://localhost:8080/health
```

The authorization service needs PostgreSQL and its JWT key pair. The image carries neither, so each deployment supplies them at runtime.

The alerting service starts alone on H2 with Kafka off. Its API takes the authorization service's tokens: it calls `AUTH_SERVICE_URL` (default `http://localhost:8081`) and, while that service is down, checks the token with the public key at `AUTH_JWT_PUBLIC_KEY_LOCATION`, mounted at runtime:

```bash
docker run --rm -p 8082:8082 ghcr.io/caiocv18/vortex-alerting-service:edge
curl http://localhost:8082/actuator/health
```

## Data pipeline

An Apache Beam pipeline in Python takes the inventory and account events to BigQuery on Google Cloud ([ADR 0008](docs/adr/0008-data-pipeline-on-google-cloud-with-pseudonymization.md)). Raw events, with personal data, stay in an ingestion project for 30 days. Curated events replace usernames and e-mail addresses with HMAC-SHA256 pseudonyms and IP addresses with their networks. Analysts read only views in a second project, authorized on the curated dataset, and the pseudonyms still join: the same user has the same `user_key` in movements and in logins.

It runs on the DirectRunner locally and as a Dataflow batch job on Google Cloud, with Cloud Storage for the events and the quarantine, the key in Secret Manager and a policy tag on the raw columns with personal data, behind a budget and a kill-switch. A PySpark batch on Dataproc Serverless (Serverless for Apache Spark) aggregates the curated movements per day and product into BigQuery. How to run it: [data/README.md](data/README.md).

## Decisions

The [architecture decision records](docs/adr/README.md) explain the choices that shape the code, each with the alternatives that lost and what it costs. The index has all of them. Five to start with:

- [A separate authorization service, in Quarkus, with RS256 tokens](docs/adr/0024-separate-authorization-service-in-quarkus-with-rs256-tokens.md)
- [The message broker is chosen by profile](docs/adr/0025-message-broker-chosen-by-profile.md)
- [Stock alerts in a separate Kotlin service](docs/adr/0013-stock-alerts-in-a-kotlin-service.md)
- [A Beam pipeline into BigQuery, across two Google Cloud projects, with pseudonymization](docs/adr/0008-data-pipeline-on-google-cloud-with-pseudonymization.md)
- [A read-only MCP server inside the application service](docs/adr/0015-read-only-mcp-server-in-the-application-service.md), which later got [one tool that writes](docs/adr/0016-idempotent-replenishment-and-an-api-key-for-the-mcp-server.md)

## Repository layout

```text
backend/
  vortex-application-service/     Spring Boot API: inventory, reports, messaging
  vortex-authorization-service/   Quarkus API: accounts, tokens, roles
  vortex-alerting-service/        Kotlin API: minimum stock rules and alerts from the Kafka movements
frontend/
  vortex-application-service/     Vue inventory app
  vortex-authorization-service/   React sign-in app
data/                             Beam pipeline, table schemas and scripts (Google Cloud)
infra/                            Docker Compose files, Oracle, Kafka, RabbitMQ, SQS, Terraform
charts/vortex/                    Helm chart of the light mode
scripts/                          Test, memory and maintenance scripts
docs/
  adr/                            Architecture decision records
  security/                       Role matrix
  application/                    OpenAPI snapshot of the application service
  tcc/                            Capstone documents (Portuguese)
  archive/                        Historical material (Portuguese)
start-vortex.sh                   Launcher
```

## License

[Apache License 2.0](LICENSE).

## Author

[caiocv18](https://github.com/caiocv18) on GitHub.
