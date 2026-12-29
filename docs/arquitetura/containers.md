# Containers (C4 level 2)

*[Leia em português](containers.pt-BR.md)*

```mermaid
flowchart LR
    user([Inventory user])
    agent[Agent<br/>MCP client]
    subgraph vortex [Vortex]
        signin[Sign-in app<br/>React 19, nginx<br/>:3001]
        inventory[Inventory app<br/>Vue 3 + Vuetify, nginx<br/>:5173]
        app[Application service<br/>Spring Boot 4.2<br/>:8080]
        auth[Authorization service<br/>Quarkus 3.40<br/>:8081]
        alerting[Alerting service<br/>Kotlin, Spring Boot 4.2<br/>:8082]
        appdb[(Inventory database<br/>H2, PostgreSQL or<br/>Oracle Free by profile)]
        authdb[(Accounts database<br/>PostgreSQL 18)]
        alertdb[(Alerts database<br/>H2 or PostgreSQL 18)]
        broker{{Message broker<br/>Kafka, RabbitMQ or SNS + SQS<br/>optional, one per profile}}
        pipeline[Data pipeline<br/>Apache Beam, batch]
        spark[Spark aggregate<br/>PySpark on Dataproc<br/>Serverless, batch]
    end
    otelcol[otelcol<br/>OTLP :4317, :4318<br/>optional]
    otel[otel-lgtm<br/>Grafana :3030<br/>optional]
    bq[(BigQuery<br/>raw, curated, analytics, spark)]
    mail[SMTP server]
    turnward[Turnward<br/>alert webhook]

    user --> signin
    user --> inventory
    agent -->|/mcp, Bearer JWT or API key<br/>MCP, read tools and replenishment| app
    signin -->|sign-up, sign-in, recovery<br/>REST| auth
    signin -.->|redirect with a refresh<br/>token in the fragment| inventory
    inventory -->|refresh, logout<br/>REST| auth
    inventory -->|/api, Bearer JWT<br/>REST| app
    app -->|validate-token per request;<br/>public key as fallback| auth
    app -->|JPA, Flyway| appdb
    auth -->|Panache, Flyway| authdb
    app -->|movements, products, alerts,<br/>reports, audit| broker
    broker -->|listeners of the same service| app
    broker -->|vortex.movimento.estoque, own group;<br/>or its own SQS queue on the SNS topic| alerting
    alerting -->|JPA, Flyway| alertdb
    alerting -->|Alertmanager payload, optional;<br/>pending alerts, at least once| turnward
    alerting -->|validate-token per request;<br/>public key as fallback| auth
    auth -->|user events<br/>kafka or rabbitmq profile| broker
    auth --> mail
    app -.->|OTLP| otelcol
    auth -.->|OTLP| otelcol
    alerting -.->|OTLP| otelcol
    otelcol -.->|OTLP| otel
    pipeline -->|NDJSON load or<br/>Dataflow batch load| bq
    bq <-->|Storage Read API: curated movements;<br/>Storage Write API: daily aggregate| spark

    classDef person fill:#08427b,color:#fff,stroke:#052e56
    classDef container fill:#438dd5,color:#fff,stroke:#2e6295
    classDef store fill:#438dd5,color:#fff,stroke:#2e6295
    classDef external fill:#999,color:#fff,stroke:#6b6b6b
    class user person
    class signin,inventory,app,auth,alerting,broker,pipeline,spark container
    class appdb,authdb,alertdb store
    class otelcol,otel,bq,mail,agent,turnward external
```

| Legend | |
|---|---|
| Solid arrow | Synchronous call or write |
| Dotted arrow | Redirect or optional telemetry |
| Hexagon | Broker: only one is active, picked by profile |
| Cylinder | Database |
| Grey | Outside the repository's runtime |

| Container | Path | Notes |
|---|---|---|
| Sign-in app | `frontend/vortex-authorization-service` | Hands the session to the inventory app through the URL fragment |
| Inventory app | `frontend/vortex-application-service` | Client generated from `docs/application/openapi-backend.json`; nginx proxies `/api/` to the application service |
| Application service | `backend/vortex-application-service` | `MessageBrokerService` has one implementation per broker; the database comes from the profile table in the [README](../../README.md#architecture); agents read and replenish it through MCP at `/mcp`, on in `dev` only ([ADR 0015](../adr/0015-read-only-mcp-server-in-the-application-service.md), [ADR 0016](../adr/0016-idempotent-replenishment-and-an-api-key-for-the-mcp-server.md)) |
| Authorization service | `backend/vortex-authorization-service` | Issues RSA-signed JWTs; publishes `vortex-user-events` (Kafka) or `vortex.user.events` (RabbitMQ) |
| Alerting service | `backend/vortex-alerting-service` | Kotlin. Consumes the movements, applies a minimum stock rule per product and stores an alert when a movement crosses it or a withdrawal is far above the product's usual ones; posts each alert to a webhook such as Turnward's, from a queue in its own table ([ADR 0017](../adr/0017-unusual-withdrawals-and-alert-delivery-from-the-database.md)); its `/api` takes the authorization service's JWT like the application service; image on GHCR; in the cloud reads its own SQS queue subscribed to the SNS topic ([ADR 0018](../adr/0018-events-through-sns-and-sqs-in-the-cloud.md)); started by the launcher only with `-m kafka` ([ADR 0013](../adr/0013-stock-alerts-in-a-kotlin-service.md)) |
| Data pipeline | `data/pipeline` | Reads NDJSON exports of the events, pseudonymizes, writes one file per table (local run; `bigquery_sandbox` loads them) or, as a Dataflow job, appends to BigQuery |
| Spark aggregate | `data/spark` | A Serverless for Apache Spark batch (runtime 4.0) that reads `curated_movements` without the user pseudonym and appends movements per day, product and type to `vortex_spark` |
| otelcol | `infra/docker/docker-compose.observabilidade.yml`, `infra/observability/` | OpenTelemetry Collector on 4317 and 4318: forwards to otel-lgtm and, with the override, to Grafana Cloud ([ADR 0012](../adr/0012-opentelemetry-collector-in-front-with-grafana-cloud-on-demand.md)) |
| otel-lgtm | `infra/docker/docker-compose.observabilidade.yml` | Traces, metrics and logs with no agent ([ADR 0009](../adr/0009-native-opentelemetry-without-an-agent.md)); OTLP only from otelcol |

Kafka topics of the application service (`application-kafka.properties`): `vortex.movimento.estoque`,
`vortex.produto.events`, `vortex.alertas.estoque`, `vortex.relatorios.events` and `vortex.auditoria`.

## The cloud stack

The same services as the public demo runs them, on one EC2 instance with Docker Compose ([infra/cloud](../../infra/cloud/README.md), [ADR 0006](../adr/0006-on-demand-demo-instance-behind-session-manager.md)). It is tested on a development machine and has not run on the instance yet. The dashed arrow from CloudFront is the `/api` route, which stays off until the origin has a certificate.

```mermaid
flowchart LR
    user([Visitor])
    cloudfront[CloudFront<br/>both apps, from S3]
    subgraph instance [EC2 t4g.small]
        subgraph host [host network]
            gateway[Gateway<br/>nginx<br/>:443]
            app[Application service<br/>127.0.0.1:8080]
            alerting[Alerting service<br/>127.0.0.1:8082]
        end
        subgraph bridge [bridge network]
            auth[Authorization service<br/>127.0.0.1:8081]
            db[(PostgreSQL 18 + pgvector<br/>127.0.0.1:5432)]
            otelcol[otelcol<br/>127.0.0.1:4318]
        end
        role[Instance role<br/>metadata, hop limit 1]
    end
    messaging{{SNS topic and<br/>SQS queues}}
    grafana[Grafana Cloud]

    user --> cloudfront
    cloudfront -.->|/api, with X-Origin-Verify| gateway
    gateway -->|/api/auth| auth
    gateway -->|the rest of /api| app
    app -->|validate-token| auth
    alerting -->|validate-token| auth
    app -->|vortex| db
    auth -->|vortex_auth| db
    alerting -->|vortex_alertas| db
    app -->|credentials| role
    alerting -->|credentials| role
    app -->|events| messaging
    messaging -->|movements| alerting
    app -.->|OTLP| otelcol
    auth -.->|OTLP| otelcol
    alerting -.->|OTLP| otelcol
    otelcol -.->|OTLP| grafana

    classDef person fill:#08427b,color:#fff,stroke:#052e56
    classDef container fill:#438dd5,color:#fff,stroke:#2e6295
    classDef store fill:#438dd5,color:#fff,stroke:#2e6295
    classDef external fill:#999,color:#fff,stroke:#6b6b6b
    class user person
    class gateway,app,alerting,auth,otelcol container
    class db store
    class cloudfront,role,messaging,grafana external
```

- The metadata service answers one network hop away and no further. The two services that call AWS therefore use the host's network, and a container on the bridge has no way to the instance role.
- One PostgreSQL holds one database and one owner per service. The fourth database, `turnward`, is ready for a service that does not run here yet.
- Only the gateway listens outside the instance. It refuses a request without the header that CloudFront adds, and has no route to the alerting service.
