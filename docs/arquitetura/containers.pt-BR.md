# Containers (C4 nível 2)

*[Read in English](containers.md)*

```mermaid
flowchart LR
    user([Usuário do estoque])
    agent[Agente<br/>cliente MCP]
    subgraph vortex [Vortex]
        signin[App de login<br/>React 19, nginx<br/>:3001]
        inventory[App de estoque<br/>Vue 3 + Vuetify, nginx<br/>:5173]
        app[Serviço de aplicação<br/>Spring Boot 4.2<br/>:8080]
        auth[Serviço de autorização<br/>Quarkus 3.40<br/>:8081]
        alerting[Serviço de alertas<br/>Kotlin, Spring Boot 4.2<br/>:8082]
        appdb[(Banco do estoque<br/>H2, PostgreSQL ou<br/>Oracle Free por perfil)]
        authdb[(Banco de contas<br/>PostgreSQL 18)]
        alertdb[(Banco de alertas<br/>H2 ou PostgreSQL 18)]
        broker{{Broker de mensagens<br/>Kafka, RabbitMQ ou SNS + SQS<br/>opcional, um por perfil}}
        pipeline[Pipeline de dados<br/>Apache Beam, em lote]
        spark[Agregado Spark<br/>PySpark no Dataproc<br/>Serverless, em lote]
    end
    otelcol[otelcol<br/>OTLP :4317, :4318<br/>opcional]
    otel[otel-lgtm<br/>Grafana :3030<br/>opcional]
    bq[(BigQuery<br/>raw, curated, analytics, spark)]
    mail[Servidor SMTP]
    turnward[Turnward<br/>webhook de alertas]

    user --> signin
    user --> inventory
    agent -->|/mcp, Bearer JWT ou API key<br/>MCP, tools de leitura e reposição| app
    signin -->|cadastro, login, recuperação<br/>REST| auth
    signin -.->|redireciona com o refresh<br/>token no fragmento| inventory
    inventory -->|refresh, logout<br/>REST| auth
    inventory -->|/api, Bearer JWT<br/>REST| app
    app -->|validate-token a cada requisição;<br/>chave pública no fallback| auth
    app -->|JPA, Flyway| appdb
    auth -->|Panache, Flyway| authdb
    app -->|movimentos, produtos, alertas,<br/>relatórios, auditoria| broker
    broker -->|listeners do mesmo serviço| app
    broker -->|vortex.movimento.estoque, grupo próprio;<br/>ou fila SQS própria no tópico SNS| alerting
    alerting -->|JPA, Flyway| alertdb
    alerting -->|payload do Alertmanager, opcional;<br/>alertas pendentes, pelo menos uma vez| turnward
    alerting -->|validate-token a cada requisição;<br/>chave pública no fallback| auth
    auth -->|eventos de usuário<br/>perfil kafka ou rabbitmq| broker
    auth --> mail
    app -.->|OTLP| otelcol
    auth -.->|OTLP| otelcol
    alerting -.->|OTLP| otelcol
    otelcol -.->|OTLP| otel
    pipeline -->|carga NDJSON ou<br/>carga em lote do Dataflow| bq
    bq <-->|Storage Read API: movimentos curados;<br/>Storage Write API: agregado diário| spark

    classDef person fill:#08427b,color:#fff,stroke:#052e56
    classDef container fill:#438dd5,color:#fff,stroke:#2e6295
    classDef store fill:#438dd5,color:#fff,stroke:#2e6295
    classDef external fill:#999,color:#fff,stroke:#6b6b6b
    class user person
    class signin,inventory,app,auth,alerting,broker,pipeline,spark container
    class appdb,authdb,alertdb store
    class otelcol,otel,bq,mail,agent,turnward external
```

| Legenda | |
|---|---|
| Seta cheia | Chamada síncrona ou escrita |
| Seta pontilhada | Redirecionamento ou telemetria opcional |
| Hexágono | Broker: só um fica ativo, escolhido pelo perfil |
| Cilindro | Banco de dados |
| Cinza | Fora do runtime do repositório |

| Container | Caminho | Observações |
|---|---|---|
| App de login | `frontend/vortex-authorization-service` | Passa a sessão ao app de estoque pelo fragmento da URL |
| App de estoque | `frontend/vortex-application-service` | Cliente gerado de `docs/application/openapi-backend.json`; o nginx repassa `/api/` ao serviço de aplicação |
| Serviço de aplicação | `backend/vortex-application-service` | `MessageBrokerService` tem uma implementação por broker; o banco sai da tabela de perfis do [README](../../README.pt-BR.md#arquitetura); agentes o leem e repõem por MCP em `/mcp`, ligado só no `dev` ([ADR 0015](../adr/0015-read-only-mcp-server-in-the-application-service.md), [ADR 0016](../adr/0016-idempotent-replenishment-and-an-api-key-for-the-mcp-server.md)) |
| Serviço de autorização | `backend/vortex-authorization-service` | Emite JWT assinado com RSA; publica `vortex-user-events` (Kafka) ou `vortex.user.events` (RabbitMQ) |
| Serviço de alertas | `backend/vortex-alerting-service` | Kotlin. Consome os movimentos, aplica uma regra de estoque mínimo por produto e grava um alerta quando um movimento a atravessa ou quando uma saída fica muito acima das habituais do produto; envia cada alerta a um webhook como o do Turnward, a partir de uma fila na própria tabela ([ADR 0017](../adr/0017-unusual-withdrawals-and-alert-delivery-from-the-database.md)); a `/api` dele aceita o JWT do serviço de autorização como o serviço de aplicação; imagem no GHCR; na nuvem lê a própria fila SQS assinada no tópico SNS ([ADR 0018](../adr/0018-events-through-sns-and-sqs-in-the-cloud.md)); o launcher só o sobe com `-m kafka` ([ADR 0013](../adr/0013-stock-alerts-in-a-kotlin-service.md)) |
| Pipeline de dados | `data/pipeline` | Lê exportações NDJSON dos eventos, pseudonimiza e grava um arquivo por tabela (execução local; o `bigquery_sandbox` carrega) ou, como job do Dataflow, acrescenta no BigQuery |
| Agregado Spark | `data/spark` | Batch do Serverless for Apache Spark (runtime 4.0) que lê `curated_movements` sem o pseudônimo do usuário e acrescenta movimentos por dia, produto e tipo em `vortex_spark` |
| otelcol | `infra/docker/docker-compose.observabilidade.yml`, `infra/observability/` | OpenTelemetry Collector na 4317 e na 4318: repassa ao otel-lgtm e, com o override, ao Grafana Cloud ([ADR 0012](../adr/0012-opentelemetry-collector-in-front-with-grafana-cloud-on-demand.md)) |
| otel-lgtm | `infra/docker/docker-compose.observabilidade.yml` | Traces, métricas e logs sem agente ([ADR 0009](../adr/0009-native-opentelemetry-without-an-agent.md)); OTLP só a partir do otelcol |

Tópicos Kafka do serviço de aplicação (`application-kafka.properties`): `vortex.movimento.estoque`,
`vortex.produto.events`, `vortex.alertas.estoque`, `vortex.relatorios.events` e `vortex.auditoria`.

## A pilha da nuvem

Os mesmos serviços como a demo pública os roda, numa instância EC2 com Docker Compose ([infra/cloud](../../infra/cloud/README.md), [ADR 0006](../adr/0006-on-demand-demo-instance-behind-session-manager.md)). Ela é testada numa máquina de desenvolvimento e ainda não rodou na instância. A seta tracejada do CloudFront é a rota `/api`, que fica desligada até a origem ter certificado.

```mermaid
flowchart LR
    user([Visitante])
    cloudfront[CloudFront<br/>os dois apps, do S3]
    subgraph instance [EC2 t4g.small]
        subgraph host [rede do host]
            gateway[Gateway<br/>nginx<br/>:443]
            app[Serviço de aplicação<br/>127.0.0.1:8080]
            alerting[Serviço de alertas<br/>127.0.0.1:8082]
        end
        subgraph bridge [rede bridge]
            auth[Serviço de autorização<br/>127.0.0.1:8081]
            db[(PostgreSQL 18 + pgvector<br/>127.0.0.1:5432)]
            otelcol[otelcol<br/>127.0.0.1:4318]
        end
        role[Papel da instância<br/>metadados, hop limit 1]
    end
    messaging{{Tópico SNS e<br/>filas SQS}}
    grafana[Grafana Cloud]

    user --> cloudfront
    cloudfront -.->|/api, com X-Origin-Verify| gateway
    gateway -->|/api/auth| auth
    gateway -->|o resto de /api| app
    app -->|validate-token| auth
    alerting -->|validate-token| auth
    app -->|vortex| db
    auth -->|vortex_auth| db
    alerting -->|vortex_alertas| db
    app -->|credenciais| role
    alerting -->|credenciais| role
    app -->|eventos| messaging
    messaging -->|movimentos| alerting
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

- O serviço de metadados responde a um salto de rede e não mais que isso. Os dois serviços que chamam a AWS usam por isso a rede do host, e um container na bridge não alcança o papel da instância.
- Um PostgreSQL guarda um banco e um dono por serviço. O quarto banco, `turnward`, está pronto para um serviço que ainda não roda aqui.
- Só o gateway escuta fora da instância. Ele recusa a requisição sem o cabeçalho que o CloudFront acrescenta e não tem rota para o serviço de alertas.
