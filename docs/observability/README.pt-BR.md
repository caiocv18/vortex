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
| `infra/observability/grafana/dashboards/` | `vortex-red.json`, `vortex-use.json` e `vortex-slo.json`, provisionados na pasta **Vortex** e importáveis no Grafana Cloud |
| `infra/observability/grafana/provisioning/dashboards/vortex.yaml` | O provider que lê esses JSON dentro do `otel-lgtm` |
| `infra/observability/grafana/alerting/` | As três regras de alerta, o contact point `turnward-webhook` e a política de notificação |
| `docs/observability/alert-webhook-sample.json` | O corpo real que o Grafana postou quando uma regra disparou, e `alert-webhook-sample-resolved.json` para a resolução: o contrato do adapter web do Turnward |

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

## Dashboards, SLO e alertas

O mesmo `up -d` provisiona três dashboards na pasta **Vortex** e três regras de alerta, sem clique ([ADR 0014](../adr/0014-slo-and-burn-rate-alerts-as-code.md)):

| Dashboard | O que mostra |
|---|---|
| Vortex — RED por endpoint (`/d/vortex-red`) | Taxa, fração de 5xx, p95, p99 e máximo do `http.server.requests` por `job` e `uri` |
| Vortex — USE da JVM e do Hikari (`/d/vortex-use`) | CPU, heap, tempo e overhead de GC, threads e o pool do Hikari: ativas, ociosas, máximo, pendentes, tempo de aquisição e timeouts |
| Vortex — SLO dos relatórios (7 dias) (`/d/vortex-slo`) | Os dois SLIs em 7 dias, o orçamento de erro que sobra e o burn rate em 1 h e 5 min, por relatório |

Os objetivos, em 7 dias e por endpoint de relatório (`/api/relatorios/lucro-por-produto` e `/api/relatorios/produtos-por-tipo`):

- **Disponibilidade de 99,5%:** requisições sem 5xx. Orçamento de 0,5%.
- **Latência de 95% abaixo de 300 ms:** o bucket `le="300"` sobre o total. Orçamento de 5%.

Burn rate é a fração ruim numa janela dividida pelo orçamento: em 1, o orçamento dura exatamente os 7 dias. As duas regras de burn rate disparam quando a janela de 1 h **e** a de 5 min passam de 14,4 (cerca de 8,6% do orçamento da semana numa hora); a janela curta apaga o alerta poucos minutos depois que a causa para. A terceira regra dispara quando o p95 fica acima de 300 ms por 5 minutos. As três têm `noDataState` e `execErrState` em `OK`: uma demo que dorme não tem série, e isso não pode acordar ninguém.

O que ter em mente ao ler:

- O serviço de aplicação só tem buckets em 100, 300, 500 e 1000 ms (`management.metrics.distribution.slo.http.server.requests`), então o p95 e o p99 são aproximados e marcam 1000 acima de um segundo. O serviço de autorização exporta só `le="+Inf"`, então as linhas RED dele mostram taxa e erro, sem percentil.
- Os thresholds do k6 em `load/k6/relatorios.js` continuam em 500 ms: eles barram uma regressão numa rodada, e o SLO é a promessa da semana.
- Até o `GlobalExceptionHandler` responder 400, uma chamada a `/api/relatorios/produtos-por-tipo` sem `tipoProdutoId` é um 500 e gasta o orçamento de disponibilidade desse relatório. Rota inexistente fica fora do SLO (a `uri` dela não é uma das duas).
- O SLO só cobre o tempo com dado: o dado local vai embora no `down`, e a nuvem só vê as horas em que a demo roda.
- Requisições de antes dos buckets (o Grafana Cloud guarda tráfego de antes de 10/12/2026, 00:40 BRT) contam no total mas nunca caem no `le="300"`, então o SLI de latência de 7 dias sai baixo demais até a janela inteira ser posterior à mudança. Visto no primeiro import: 17,5% no relatório de lucro. Os burn rates de 1 h e 5 min não sofrem isso depois da primeira hora.

O contact point `turnward-webhook` posta em `VORTEX_ALERT_WEBHOOK_URL`, por padrão `http://host.docker.internal:9095/grafana`, um eco no host alcançado pelo `extra_hosts: host-gateway`. Para mandar ao Turnward, exporte a URL do adapter antes do `up -d`. Confira o que foi provisionado pela API:

```bash
curl -s 'http://localhost:3030/api/search?query=Vortex' | jq -r '.[].uid'
curl -s http://localhost:3030/api/v1/provisioning/alert-rules | jq '.[] | {title, noDataState, execErrState}'
curl -s http://localhost:3030/api/prometheus/grafana/api/v1/alerts | jq '.data.alerts[] | {alertname: .labels.alertname, uri: .labels.uri, state}'
```

### Fazer uma regra disparar

As regras de latência disparam sob o teste de carga contra o código de antes do conserto do N+1. A pilha de carga do [load/README.md](../../load/README.md) roda o commit do checkout, então construa o antigo numa worktree e passe os buckets em JSON, o que deixa aquele commit intocado:

```bash
git worktree add ../vortex-bbe9b8a bbe9b8a
cd ../vortex-bbe9b8a/backend/vortex-application-service && ./mvnw -q -DskipTests package
mkdir -p target/leve && cp target/backend-*.jar target/leve/
```

Na worktree, ligue o `load/.env` e o `jwt/publicKey.pem` do serviço de autorização do checkout principal, suba um eco na porta 9095 que grava cada corpo de POST num arquivo, rode `SPRING_APPLICATION_JSON='{"management.metrics.distribution.slo.http.server.requests":"100ms,300ms,500ms,1s"}' ./load/perf.sh app` e, do checkout principal, o serviço k6 com `-e DURATION=7m`.

Medido em 10/12/2026 (modo leve, `perf-db`, o Windows com 0,2 a 1,4 GB livres): contra o `bbe9b8a`, o p95 do relatório de lucro foi de 22,8 s e o do relatório por tipo de 3,1 s. A regra de burn rate de latência disparou para os dois relatórios a 20x, a de p95 veio em seguida para os dois, e a de disponibilidade ficou em `Normal (NoData)`. Depois, com o código consertado sob a mesma carga, os dois alertas de burn rate e os dois de p95 foram resolvidos em minutos e nada novo disparou. O primeiro corpo que o eco recebeu é o `alert-webhook-sample.json`, e a resolução do mesmo alerta é o `alert-webhook-sample-resolved.json`. O corpo do Grafana é o do Alertmanager mais `orgId`, `state`, `title`, `message`, `values` e as URLs do dashboard e do painel.

### Importar os dashboards no Grafana Cloud

Os dashboards leem o Prometheus pela variável `datasource`, então os mesmos arquivos importam como estão: na stack, **Dashboards → New → Import**, envie um JSON por vez e escolha `grafanacloud-prom` no seletor **Prometheus** do dashboard se a stack tiver mais de um datasource Prometheus. As regras e o contact point não são importados: o arquivo de política substitui a árvore inteira de notificação da organização, e o webhook precisa de um Turnward público. Para levá-los depois, crie-os pelo provisioning de alertas da stack (ou pela API dela) a partir dos mesmos YAML, com `datasourceUid: grafanacloud-prom`.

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
| `otelcol_receiver_refused_*` cresce | O `memory_limiter` está recusando dados acima de 150 MiB de heap (`limit_mib` 200 menos `spike_limit_mib` 50); os SDKs tentam de novo. Diminua o tráfego ou aumente `limit_mib` e `mem_limit` juntos |
| `otelcol_exporter_send_failed_*{exporter="otlp_http/grafana-cloud"}` cresce | Recusa do gateway (401: instance ID ou token; 403: token sem o escopo de escrita) ou sem rede. O exporter local não é afetado |
