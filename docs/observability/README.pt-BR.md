# Observabilidade

*[Read in English](README.md)*

Os dois backends exportam traces, métricas e logs por OTLP ([ADR 0009](../adr/0009-native-opentelemetry-without-an-agent.md)). Localmente eles passam por um OpenTelemetry Collector até o `otel-lgtm`, e o mesmo collector pode copiar tudo para o Grafana Cloud assim que os três valores dele estiverem num `.env` ([ADR 0012](../adr/0012-opentelemetry-collector-in-front-with-grafana-cloud-on-demand.md)).

```mermaid
flowchart LR
    app[Serviço de aplicação<br/>:8080]
    auth[Serviço de autorização<br/>:8081]
    col[otelcol<br/>127.0.0.1:4317, :4318]
    lgtm[otel-lgtm<br/>Tempo, Loki, Prometheus<br/>Grafana 127.0.0.1:3030]
    cloud[Grafana Cloud<br/>gateway OTLP]

    app -->|OTLP HTTP| col
    auth -->|OTLP HTTP| col
    col -->|otlp_http/lgtm| lgtm
    col -.->|otlp_http/grafana-cloud<br/>só com o override| cloud
```

| Arquivo | O que tem |
|---|---|
| `infra/docker/docker-compose.observabilidade.yml` | `otel-lgtm` (Grafana na 3030) e `otelcol` (OTLP na 4317 e na 4318, métricas próprias na 8888, health na 13133), tudo no loopback |
| `infra/observability/otelcol.yaml` | O collector sozinho: receiver `otlp`, `memory_limiter` e `batch`, exporter para o `otel-lgtm` |
| `infra/observability/otelcol.grafana-cloud.yaml` | Mesclado por cima: `basic_auth` e o exporter do Grafana Cloud em todo pipeline |
| `infra/docker/docker-compose.observabilidade.grafana-cloud.yml` | Carrega o segundo arquivo e passa as três variáveis, sem subir se alguma estiver vazia |
| `infra/observability/.env.example` | Os nomes das três variáveis, vazios; copie para `.env` (ignorado pelo git) |

## Rodar localmente

```bash
docker compose -f infra/docker/docker-compose.observabilidade.yml up -d
VORTEX_OTEL_ENABLED=true ./start-vortex.sh --modo leve -e dev -m none --no-interaction
```

Os serviços mantêm o `VORTEX_OTEL_ENDPOINT` padrão (`http://localhost:4318`), que agora é o collector. Use o app por um instante e abra o Grafana em http://localhost:3030: Explore → Tempo para traces, Loki para logs (uma linha abre o trace dela pelo `trace_id`), Prometheus para métricas. Os serviços são `vortex-application-service` e `vortex-authorization-service`: `service.name` no Tempo, `service_name` no Loki e `job` no Prometheus (por exemplo `sum by (job) (http_server_requests_milliseconds_count)`). Ler páginas não gera log, então o Loki só mostra linhas depois que algo é registrado: cadastro e recuperação de senha no serviço de autorização, erros no serviço de aplicação.

Para ver que os dados passaram pelo collector, leia os contadores dele:

```bash
curl -s http://localhost:8888/metrics | grep -E '^otelcol_(receiver_accepted|exporter_sent|exporter_send_failed)'
```

`otelcol_exporter_sent_spans`, `_metric_points` e `_log_records` com `exporter="otlp_http/lgtm"` crescem enquanto o app é usado e batem com os contadores `otelcol_receiver_accepted_*`; as séries `send_failed` só aparecem depois de uma falha. `curl -s http://localhost:13133/` responde quando todos os pipelines estão rodando.

Medido em 07/12/2026 no modo leve, com dois cadastros, 120 leituras autenticadas e uma recuperação de senha: 1778 spans, 1204 pontos de métrica e 10 registros de log aceitos e enviados, nenhum recusado; um trace do relatório de lucro tem 10 spans do serviço de aplicação e 3 do de autorização; o Prometheus guardou 469 séries ativas dos dois serviços (292 e 173 na primeira contagem). O collector usou 124 MiB dos 256 MiB dele.

Pare com `docker compose -f infra/docker/docker-compose.observabilidade.yml down`; os dados moram no container e vão junto.

## Ligar o Grafana Cloud

Nada aqui cria a conta nem o token: quem é dono da conta faz os dois, uma vez.

1. No Grafana Cloud, crie um stack (o plano gratuito basta; a conta nova começa num trial de 14 dias e volta ao gratuito). No stack, o **OpenTelemetry setup** do guia de primeiros passos → **View connection details** mostra o endpoint OTLP (`https://otlp-gateway-<região>.grafana.net/otlp`) e o instance ID, o número antes dos dois-pontos no exemplo `Authorization=Basic base64(<instance id>:<token>)`.
2. Na mesma página, **Create a new token**. Esse token também leva `profiles:write`, `fleet-management:read` e `stacks:read` e não expira; para só `metrics:write`, `logs:write` e `traces:write`, crie a access policy em **Administration → Users and access → Cloud access policies**.
3. Guarde o endpoint, o instance ID e o token num item só do cofre **Dev** do 1Password: `grafana-cloud - token otlp vortex`, com o instance ID em `username`, o token em `credential` e o endpoint em `hostname`.
4. Copie o modelo e preencha os três valores a partir desse item:

   ```bash
   cp infra/observability/.env.example infra/observability/.env
   ```

   O `.env` é ignorado pelo git (`.gitignore`: `.env`, `.env.*`, menos `.env.example`); `git check-ignore -v infra/observability/.env` confirma.
5. Suba a stack com o override e o `.env`:

   ```bash
   docker compose --env-file infra/observability/.env -f infra/docker/docker-compose.observabilidade.yml -f infra/docker/docker-compose.observabilidade.grafana-cloud.yml up -d
   ```

   Com qualquer valor vazio, o Compose para antes de criar container e diz qual variável falta.
6. Confira os dois destinos nos contadores do collector: `otelcol_exporter_sent_*{exporter="otlp_http/grafana-cloud"}` tem de crescer ao lado do `otlp_http/lgtm`, sem `otelcol_exporter_send_failed_*` do exporter da nuvem (um 401 ali é instance ID ou token errado). Depois abra o Grafana do stack: o Explore mostra os mesmos dois serviços.
7. Meça as séries ativas: no stack, **Administration → Cost management → Usage** (ou a métrica `grafanacloud_instance_active_series` da fonte de dados de uso) para as métricas, e o volume ingerido de logs e traces, contra os limites do plano gratuito. Localmente os dois serviços geraram umas 470 séries (acima); se a contagem na nuvem passar do limite, descarte métricas no collector antes de saírem, não nos serviços.

Medido em 09/12/2026 (stack em `sa-east-1`, modo leve, três cadastros com uma ENTRADA e uma SAIDA cada pelo `data/scripts/seed-api.sh`, depois 60 leituras autenticadas): os dois exporters enviaram os mesmos 1029 spans, 1091 pontos de métrica e 48 registros de log, sem nenhum `send_failed`. No Explore do stack, `count by (job) ({job=~"vortex.*"})` deu 363 séries do serviço de aplicação e 213 do de autorização (576 no total, contra 475 no Prometheus local para o mesmo tráfego: a nuvem soma o `target_info` e os atributos de recurso como rótulos), o Loki contou 31 e 17 linhas de log, que somam os 48 do collector, e o Tempo guardou traces dos dois serviços. Fica abaixo de 6% das 10 mil séries ativas do plano gratuito, então nada é descartado.

Para voltar ao só-local, rode o `up -d` simples (sem o override): o Compose recria o `otelcol` com a config base e as variáveis saem do container.

## Manter o token fora de vista

- Com a nuvem ligada, `docker inspect otelcol` e `docker compose ... config` imprimem o token: não cole a saída deles em lugar nenhum.
- Os arquivos de config são montados um a um, então o `.env` nunca entra no container como arquivo.
- Token vazado se revoga nas access policies do stack, e o novo vai para o 1Password e para o `.env`.

## Problemas comuns

| Sintoma | Causa e correção |
|---|---|
| `Bind for 127.0.0.1:4318 failed: port is already allocated` | Um `otel-lgtm` subido pela versão anterior do compose ainda publica a 4318. `docker compose -f infra/docker/docker-compose.observabilidade.yml up -d` recria ele; se outro processo segura a porta, `ss -ltnp 'sport = :4318'` mostra qual |
| `otelcol_exporter_in_flight_requests` fica acima de zero e nenhum `otelcol_exporter_sent_*` aparece | O collector não alcança o `otel-lgtm` pela rede do Compose. Visto em 07/12/2026: a bridge da rede estava sem a regra de aceite em `DOCKER-FORWARD` (provavelmente perdida num reinício do Docker depois de a rede existir), então a cadeia `FORWARD` (política `DROP`) descartava o tráfego entre containers enquanto o host ainda alcançava os dois. `docker compose -f infra/docker/docker-compose.observabilidade.yml down` e `up -d` recriam a rede com a regra |
| Nada no Grafana, contadores do collector em zero | Os serviços só exportam com `VORTEX_OTEL_ENABLED=true`, e só do host (`-e dev`): com `-e prd` o serviço de aplicação roda num container sem as variáveis |
| `otelcol_receiver_refused_*` cresce | O `memory_limiter` está recusando dados perto de 200 MiB; os SDKs tentam de novo. Diminua o tráfego ou aumente `limit_mib` e `mem_limit` juntos |
| `otelcol_exporter_send_failed_*{exporter="otlp_http/grafana-cloud"}` cresce | Recusa do gateway (401: instance ID ou token; 403: token sem o escopo de escrita) ou sem rede. O exporter local não é afetado |
