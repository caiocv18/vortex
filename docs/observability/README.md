# Observability

*[Leia em português](README.pt-BR.md)*

Both backends export traces, metrics and logs over OTLP ([ADR 0009](../adr/0009-native-opentelemetry-without-an-agent.md)). Locally they go through an OpenTelemetry Collector into `otel-lgtm`, and the same collector can copy everything to Grafana Cloud once its three values are in a `.env` ([ADR 0012](../adr/0012-opentelemetry-collector-in-front-with-grafana-cloud-on-demand.md)).

```mermaid
flowchart LR
    app[Application service<br/>:8080]
    auth[Authorization service<br/>:8081]
    col[otelcol<br/>127.0.0.1:4317, :4318]
    lgtm[otel-lgtm<br/>Tempo, Loki, Prometheus<br/>Grafana 127.0.0.1:3030]
    cloud[Grafana Cloud<br/>OTLP gateway]

    app -->|OTLP HTTP| col
    auth -->|OTLP HTTP| col
    col -->|otlp_http/lgtm| lgtm
    col -.->|otlp_http/grafana-cloud<br/>only with the override| cloud
```

| File | What it holds |
|---|---|
| `infra/docker/docker-compose.observabilidade.yml` | `otel-lgtm` (Grafana on 3030) and `otelcol` (OTLP on 4317 and 4318, its own metrics on 8888, health on 13133), all on the loopback |
| `infra/observability/otelcol.yaml` | The collector alone: `otlp` receiver, `memory_limiter` and `batch`, exporter to `otel-lgtm` |
| `infra/observability/otelcol.grafana-cloud.yaml` | Merged on top: `basic_auth` and the Grafana Cloud exporter in every pipeline |
| `infra/docker/docker-compose.observabilidade.grafana-cloud.yml` | Loads the second file and passes the three variables, refusing to start if any is empty |
| `infra/observability/.env.example` | The three variable names, empty; copy it to `.env` (ignored by git) |
| `infra/observability/grafana/dashboards/` | `vortex-red.json`, `vortex-use.json` and `vortex-slo.json`, provisioned into the folder **Vortex** and importable in Grafana Cloud |
| `infra/observability/grafana/provisioning/dashboards/vortex.yaml` | The provider that reads those JSON files inside `otel-lgtm` |
| `infra/observability/grafana/alerting/` | The three alert rules, the `turnward-webhook` contact point and the notification policy |
| `docs/observability/alert-webhook-sample.json` | The real body Grafana posted when a rule fired, and `alert-webhook-sample-resolved.json` for its resolution: the contract of Turnward's web adapter |

## Run it locally

```bash
docker compose -f infra/docker/docker-compose.observabilidade.yml up -d
VORTEX_OTEL_ENABLED=true ./start-vortex.sh --modo leve -e dev -m none --no-interaction
```

The services keep their default `VORTEX_OTEL_ENDPOINT` (`http://localhost:4318`), which is now the collector. Use the app for a moment and open Grafana at http://localhost:3030: Explore → Tempo for traces, Loki for logs (a line opens its trace through `trace_id`), Prometheus for metrics. The services are `vortex-application-service` and `vortex-authorization-service`: `service.name` in Tempo, `service_name` in Loki and `job` in Prometheus (for example `sum by (job) (http_server_requests_milliseconds_count)`). Reading pages logs nothing, so Loki shows lines only after something is logged: sign-up and password recovery in the authorization service, errors in the application service.

To see that the data went through the collector, read its own counters:

```bash
curl -s http://localhost:8888/metrics | grep -E '^otelcol_(receiver_accepted|exporter_sent|exporter_send_failed)'
```

`otelcol_exporter_sent_spans`, `_metric_points` and `_log_records` with `exporter="otlp_http/lgtm"` grow while the app is in use and match the `otelcol_receiver_accepted_*` counters; the `send_failed` series appear only after a failure. `curl -s http://localhost:13133/` answers once every pipeline is running.

Measured on 2026-12-07 with the light mode, two sign-ups, 120 authenticated reads and a password recovery: 1778 spans, 1204 metric points and 10 log records accepted and sent, none refused; one trace of the profit report holds 10 spans of the application service and 3 of the authorization service; Prometheus held 469 active series for the two services (292 and 173 at the first count). The collector used 124 MiB of its 256 MiB.

Stop it with `docker compose -f infra/docker/docker-compose.observabilidade.yml down`; the data lives in the container and goes with it.

## Dashboards, SLO and alerts

The same `up -d` provisions three dashboards in the folder **Vortex** and three alert rules, with no click ([ADR 0014](../adr/0014-slo-and-burn-rate-alerts-as-code.md)):

| Dashboard | What it shows |
|---|---|
| Vortex — RED por endpoint (`/d/vortex-red`) | Rate, 5xx share, p95, p99 and max of `http.server.requests` per `job` and `uri` |
| Vortex — USE da JVM e do Hikari (`/d/vortex-use`) | CPU, heap, GC pause time and overhead, threads, and the Hikari pool: active, idle, max, pending, acquire time and timeouts |
| Vortex — SLO dos relatórios (7 dias) (`/d/vortex-slo`) | Both SLIs over 7 days, the error budget left, and the burn rate over 1 h and 5 min, per report |

The objectives, over 7 days and per report endpoint (`/api/relatorios/lucro-por-produto` and `/api/relatorios/produtos-por-tipo`):

- **Availability 99.5%:** requests without a 5xx. Budget 0.5%.
- **Latency 95% under 300 ms:** the `le="300"` bucket over the count. Budget 5%.

Burn rate is the bad share in a window divided by the budget: at 1 the budget lasts exactly the 7 days. The two burn rate rules fire when the 1 h **and** the 5 min windows are both above 14.4 (about 8.6% of the week's budget in one hour); the short window turns the alert off a few minutes after the cause stops. A third rule fires when the p95 stays above 300 ms for 5 minutes. All three have `noDataState` and `execErrState` set to `OK`: a demo that sleeps has no series, and that must not page anyone.

Things to keep in mind when reading them:

- The application service has buckets only at 100, 300, 500 and 1000 ms (`management.metrics.distribution.slo.http.server.requests`), so p95 and p99 are approximate and read 1000 above one second. The authorization service exports only `le="+Inf"`, so its RED rows show rate and errors and no percentile.
- The k6 thresholds in `load/k6/relatorios.js` stay at 500 ms: they stop a regression in one run, while the SLO is the promise over a week.
- Until the `GlobalExceptionHandler` answers 400, a call to `/api/relatorios/produtos-por-tipo` without `tipoProdutoId` is a 500 and spends that report's availability budget. An unknown route is outside the SLO (its `uri` is not one of the two).
- The SLO only covers time with data: the local data goes with `down`, and the cloud only sees the hours the demo runs.
- Requests from before the buckets existed (Grafana Cloud holds traffic from before 2026-12-10, 00:40 BRT) count in the total but can never land in `le="300"`, so the 7-day latency SLI reads too low until the whole window is newer than the change. Seen on the first import: 17.5% for the profit report. The 1 h and 5 min burn rates are not affected after the first hour.

The `turnward-webhook` contact point posts to `VORTEX_ALERT_WEBHOOK_URL`, by default `http://host.docker.internal:9095/grafana`, an echo on the host reached through `extra_hosts: host-gateway`. To send to Turnward, export the adapter's URL before `up -d`. Check what was provisioned through the API:

```bash
curl -s 'http://localhost:3030/api/search?query=Vortex' | jq -r '.[].uid'
curl -s http://localhost:3030/api/v1/provisioning/alert-rules | jq '.[] | {title, noDataState, execErrState}'
curl -s http://localhost:3030/api/prometheus/grafana/api/v1/alerts | jq '.data.alerts[] | {alertname: .labels.alertname, uri: .labels.uri, state}'
```

### Make a rule fire

The latency rules fire under the load test against the code before the N+1 fix. The load stack of [load/README.md](../../load/README.md) runs the checked-out commit, so build the old one in a worktree and pass the buckets as JSON, which leaves that commit untouched:

```bash
git worktree add ../vortex-bbe9b8a bbe9b8a
cd ../vortex-bbe9b8a/backend/vortex-application-service && ./mvnw -q -DskipTests package
mkdir -p target/leve && cp target/backend-*.jar target/leve/
```

In the worktree, link `load/.env` and the authorization service's `jwt/publicKey.pem` from the main checkout, start an echo on port 9095 that writes each POST body to a file, then run `SPRING_APPLICATION_JSON='{"management.metrics.distribution.slo.http.server.requests":"100ms,300ms,500ms,1s"}' ./load/perf.sh app` and, from the main checkout, the k6 service with `-e DURATION=7m`.

Measured on 2026-12-10 (light mode, `perf-db`, the Windows host with 0.2 to 1.4 GB free): against `bbe9b8a` the profit report's p95 was 22.8 s and that of the report by type 3.1 s. The latency burn rate rule fired for both reports at 20x, the p95 rule followed for both, and the availability rule stayed `Normal (NoData)`. Then, with the fixed code under the same load, both burn rate alerts and both p95 alerts were resolved within minutes and nothing new fired. The first body the echo received is `alert-webhook-sample.json`, and the resolution of the same alert is `alert-webhook-sample-resolved.json`. Grafana's body is the Alertmanager one plus `orgId`, `state`, `title`, `message`, `values` and the dashboard and panel URLs.

### Import the dashboards in Grafana Cloud

The dashboards read Prometheus through the `datasource` variable, so the same files import as they are: in the stack, **Dashboards → New → Import**, upload one JSON at a time, and pick `grafanacloud-prom` in the dashboard's **Prometheus** selector if the stack has more than one Prometheus data source. The rules and the contact point are not imported: the policy file replaces the whole notification tree of the organization, and the webhook needs a public Turnward. To take them later, create them in the stack's alerting provisioning (or its API) from the same YAML, with `datasourceUid: grafanacloud-prom`.

## Turn Grafana Cloud on

Nothing here creates the account or the token: the owner of the account does both, once.

1. In Grafana Cloud, create a stack (the free tier is enough; a new account starts on a 14-day trial and falls back to free). In the stack, the getting started guide's **OpenTelemetry setup** → **View connection details** shows the OTLP endpoint (`https://otlp-gateway-<region>.grafana.net/otlp`) and the instance ID, the number before the colon in the sample `Authorization=Basic base64(<instance id>:<token>)`.
2. On the same page, **Create a new token**. That token also carries `profiles:write`, `fleet-management:read` and `stacks:read` and never expires; for only `metrics:write`, `logs:write` and `traces:write`, create the access policy under **Administration → Users and access → Cloud access policies** instead.
3. Save the endpoint, the instance ID and the token as one item in the 1Password vault **Dev**: `grafana-cloud - token otlp vortex`, with the instance ID in `username`, the token in `credential` and the endpoint in `hostname`.
4. Copy the example and fill the three values from that item:

   ```bash
   cp infra/observability/.env.example infra/observability/.env
   ```

   `.env` is ignored by git (`.gitignore`: `.env`, `.env.*`, except `.env.example`); `git check-ignore -v infra/observability/.env` confirms it.
5. Start the stack with the override and the `.env`:

   ```bash
   docker compose --env-file infra/observability/.env -f infra/docker/docker-compose.observabilidade.yml -f infra/docker/docker-compose.observabilidade.grafana-cloud.yml up -d
   ```

   With any value empty, Compose stops before creating a container and names the missing variable.
6. Check both destinations in the collector's counters: `otelcol_exporter_sent_*{exporter="otlp_http/grafana-cloud"}` must grow beside `otlp_http/lgtm`, with no `otelcol_exporter_send_failed_*` for the cloud exporter (a 401 there means a wrong instance ID or token). Then open the stack's Grafana: Explore shows the same two services.
7. Measure the active series: in the stack, **Administration → Cost management → Usage** (or the `grafanacloud_instance_active_series` metric of the usage data source) for the metrics, and the ingested volume of logs and traces, against the free tier's limits. Locally the two services made about 470 series (above); if the cloud count grows past the limit, drop metrics in the collector before they leave, not in the services.

Measured on 2026-12-09 (stack in `sa-east-1`, light mode, three sign-ups with an ENTRADA and a SAIDA each from `data/scripts/seed-api.sh`, then 60 authenticated reads): both exporters sent the same 1029 spans, 1091 metric points and 48 log records, with no `send_failed`. In the stack's Explore, `count by (job) ({job=~"vortex.*"})` gave 363 series for the application service and 213 for the authorization service (576 in all, against 475 in the local Prometheus for the same traffic: the cloud adds `target_info` and resource attributes as labels), Loki counted 31 and 17 log lines, which add up to the collector's 48, and Tempo held traces of both services. That is under 6% of the free tier's 10k active series, so nothing is dropped.

To go back to local only, run the plain `up -d` (without the override): Compose recreates `otelcol` with the base configuration and the variables leave the container.

## Keep the token out of sight

- With the cloud on, `docker inspect otelcol` and `docker compose ... config` print the token: do not paste their output anywhere.
- The configuration files are mounted one by one, so the `.env` never lands inside the container as a file.
- A token that leaked is revoked in the stack's access policies, and a new one goes into 1Password and the `.env`.

## Troubleshooting

| Symptom | Cause and fix |
|---|---|
| `Bind for 127.0.0.1:4318 failed: port is already allocated` | An `otel-lgtm` started by the previous version of the compose file still publishes 4318. `docker compose -f infra/docker/docker-compose.observabilidade.yml up -d` recreates it; if another process holds the port, `ss -ltnp 'sport = :4318'` shows it |
| `otelcol_exporter_in_flight_requests` stays above zero and no `otelcol_exporter_sent_*` appears | The collector cannot reach `otel-lgtm` on the Compose network. Seen on 2026-12-07: the network's bridge had no `DOCKER-FORWARD` accept rule (probably lost in a Docker restart after the network was created), so the `FORWARD` chain (policy `DROP`) dropped container-to-container traffic while the host still reached both containers. `docker compose -f infra/docker/docker-compose.observabilidade.yml down` and `up -d` recreate the network with its rule |
| Nothing in Grafana, collector counters at zero | The services export only with `VORTEX_OTEL_ENABLED=true`, and only from the host (`-e dev`): with `-e prd` the application service runs in a container without the variables |
| `otelcol_receiver_refused_*` grows | `memory_limiter` is refusing data above 150 MiB of heap (`limit_mib` 200 minus `spike_limit_mib` 50); the SDKs retry. Lower the traffic or raise `limit_mib` and `mem_limit` together |
| `otelcol_exporter_send_failed_*{exporter="otlp_http/grafana-cloud"}` grows | Gateway refusal (401: instance ID or token; 403: token without the write scope) or no network. The local exporter is not affected |
