# Architecture decision records

Each record states one decision, the context that forced it, the alternatives that lost and what the decision costs. Records are never rewritten: a later decision supersedes an earlier one in a new record.

| # | Decision | Status | Date |
|---|---|---|---|
| [0001](0001-ci-per-service-with-paths-filter.md) | One CI workflow per service, gated by a paths filter | Accepted | 2026-11-13 |
| [0002](0002-explicit-role-matrix-without-hierarchy.md) | An explicit role matrix, without a role hierarchy | Accepted | 2026-11-13 |
| [0003](0003-postgres-with-flyway-for-the-cloud.md) | PostgreSQL with Flyway for the cloud demo | Accepted | 2026-11-13 |
| [0004](0004-multi-arch-images-on-ghcr.md) | Multi-arch images on GHCR, built without emulation and scanned by Trivy | Accepted | 2026-11-14 |
| [0005](0005-master-ruleset-dependabot-and-immutable-releases.md) | A master ruleset without bypass, Dependabot with a cooldown and immutable releases | Accepted | 2026-11-14 |
| [0006](0006-on-demand-demo-instance-behind-session-manager.md) | An on-demand demo instance, reached only through Session Manager | Accepted | 2026-11-14 |
| [0007](0007-static-spas-on-cloudfront.md) | Static single-page apps on S3 and CloudFront | Accepted | 2026-11-14 |
| [0008](0008-data-pipeline-on-google-cloud-with-pseudonymization.md) | A Beam pipeline into BigQuery, across two Google Cloud projects, with pseudonymization | Accepted | 2026-11-16 |
| [0009](0009-native-opentelemetry-without-an-agent.md) | Native OpenTelemetry in both backends, without an agent, exported only on demand | Accepted | 2026-11-19 |
| [0010](0010-sonarcloud-ci-based-analysis.md) | SonarCloud CI-based analysis in one workflow, with coverage for every language | Accepted | 2026-11-19 |
| [0011](0011-living-architecture-checked-in-the-pull-request.md) | Living architecture, checked in the pull request that changes it | Accepted | 2026-11-20 |
| [0012](0012-opentelemetry-collector-in-front-with-grafana-cloud-on-demand.md) | An OpenTelemetry Collector in front of the local backend, with Grafana Cloud as an opt-in second destination | Accepted | 2026-12-07 |
| [0013](0013-stock-alerts-in-a-kotlin-service.md) | Stock alerts in a separate Kotlin service | Accepted | 2026-12-08 |
| [0014](0014-slo-and-burn-rate-alerts-as-code.md) | Dashboards, a seven-day SLO and burn rate alerts as code | Accepted | 2026-12-10 |
| [0015](0015-read-only-mcp-server-in-the-application-service.md) | A read-only MCP server inside the application service | Accepted; sessions replaced by 0016 | 2026-12-15 |
| [0016](0016-idempotent-replenishment-and-an-api-key-for-the-mcp-server.md) | An idempotent replenishment tool and an API key for the MCP server | Accepted | 2026-12-15 |
| [0017](0017-unusual-withdrawals-and-alert-delivery-from-the-database.md) | Unusual withdrawals, and alerts delivered to a webhook from the database | Accepted | 2026-12-21 |
| [0018](0018-events-through-sns-and-sqs-in-the-cloud.md) | Events through SNS and SQS in the cloud | Accepted | 2026-12-21 |
| [0019](0019-signed-images-with-sbom-and-provenance.md) | Signed images, with an SBOM and provenance | Accepted | 2026-12-28 |
| [0020](0020-secret-and-dependency-review-in-pull-requests.md) | Secret and dependency review in pull requests | Accepted | 2026-12-28 |
| [0021](0021-read-only-sql-for-the-stock-chat.md) | Read-only SQL for the stock chat | Accepted | 2026-12-28 |
| [0022](0022-refresh-token-rotation-and-reuse-detection.md) | Refresh token rotation and reuse detection | Accepted | 2026-12-28 |
| [0023](0023-helm-chart-for-the-light-mode.md) | A Helm chart of our own for the light mode | Accepted | 2026-12-29 |
| [0024](0024-separate-authorization-service-in-quarkus-with-rs256-tokens.md) | A separate authorization service, in Quarkus, with RS256 tokens | Accepted | 2026-12-28 |
| [0025](0025-message-broker-chosen-by-profile.md) | The message broker is chosen by profile | Accepted | 2026-12-28 |

A new record takes the next number and the sections Status, Date, Context, Decision, Alternatives considered, Consequences and References.
