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
| `otelcol_receiver_refused_*` grows | `memory_limiter` is refusing data near 200 MiB; the SDKs retry. Lower the traffic or raise `limit_mib` and `mem_limit` together |
| `otelcol_exporter_send_failed_*{exporter="otlp_http/grafana-cloud"}` grows | Gateway refusal (401: instance ID or token; 403: token without the write scope) or no network. The local exporter is not affected |
