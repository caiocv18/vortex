# 12. An OpenTelemetry Collector in front of the local backend, with Grafana Cloud as an opt-in second destination

- **Status:** Accepted
- **Date:** 2026-12-07

## Context

[ADR 0009](0009-native-opentelemetry-without-an-agent.md) made both backends export OTLP over HTTP to `VORTEX_OTEL_ENDPOINT`, default `http://localhost:4318`, where the `otel-lgtm` container listened. It left Grafana Cloud as a later step, "with the same OTLP export pointed at its gateway through `VORTEX_OTEL_ENDPOINT`".

Facts that shaped this decision, as of 2026-12-07:

- Pointing the services straight at the Grafana Cloud gateway means one destination at a time: either the local Grafana or the cloud, and the basic auth header would have to be configured in both services, in two different configuration systems (Spring Boot properties and Quarkus OTLP headers).
- The OpenTelemetry Collector fans one input out to several exporters, each with its own queue and retries, and adds basic auth through the `basicauth` extension of the `contrib` distribution.
- `otel/opentelemetry-collector-contrib` 0.166.0 is the latest release (2026-11-25). Its image has no shell, so Compose cannot run a health check inside it.
- The collector merges several `--config` files: maps merge key by key, lists are replaced whole. It expands `${env:VAR}` to an empty string when the variable is unset, and its validation refuses only an empty exporter endpoint; an empty basic auth user or password passes and becomes a 401 from the gateway.
- Nothing in the account exists yet on Grafana Cloud: no stack and no token.

## Decision

- **Collector in the middle:** `infra/docker/docker-compose.observabilidade.yml` adds `otelcol` (`otel/opentelemetry-collector-contrib:0.166.0`, `mem_limit: 256m`), configured by `infra/observability/otelcol.yaml`: receiver `otlp` (gRPC 4317, HTTP 4318), processors `memory_limiter` (200 MiB, 50 MiB spike) and `batch`, exporter `otlp_http/lgtm` to `http://otel-lgtm:4318` on the Compose network, and the same three pipelines for traces, metrics and logs.
- **Same port, no service change:** the collector takes `127.0.0.1:4317` and `127.0.0.1:4318`, and `otel-lgtm` stops publishing them (it keeps only Grafana on 3030). The services keep reading `VORTEX_OTEL_ENDPOINT` with its default, so neither backend changes; `OTEL_EXPORTER_OTLP_ENDPOINT` is not read by either, because ADR 0009 gave both services one variable of their own.
- **Evidence that data went through it:** the collector's own metrics on `127.0.0.1:8888` (`otelcol_receiver_accepted_*`, `otelcol_exporter_sent_*` and `otelcol_exporter_send_failed_*` per exporter) and the `health_check` extension on `127.0.0.1:13133`.
- **Grafana Cloud only on request:** `infra/observability/otelcol.grafana-cloud.yaml` adds `basicauth/grafana-cloud` and `otlp_http/grafana-cloud` and lists both exporters in each pipeline. It is loaded only by the Compose override `infra/docker/docker-compose.observabilidade.grafana-cloud.yml`, run with `--env-file infra/observability/.env`. The override passes `GRAFANA_CLOUD_OTLP_ENDPOINT`, `GRAFANA_CLOUD_INSTANCE_ID` and `GRAFANA_CLOUD_API_TOKEN` with `:?`, so Compose stops before creating anything when any of them is empty. `infra/observability/.env.example` holds the empty names; the `.env` is ignored by git. The token lives in 1Password and the owner of the account copies it into the `.env`.
- **The cloud cannot hold the local pipeline:** the cloud exporter has its own sending queue, bounded by size (32 MiB of serialized data, `sizer: bytes`) and not by request count, and gives up retrying after five minutes. Every exporter queue lives in the heap that `memory_limiter` watches, so a queue of 1000 full batches could reach its 150 MiB soft limit during a gateway outage and make the receiver refuse data for the local exporter too; the byte bound makes the cloud queue fill and drop cloud data first. Not exercised yet: there is no gateway to take down.
- **Mounts:** the two configuration files are mounted one by one, read-only, so the `.env` beside them never enters the container as a file.

## Alternatives considered

- **Point the services at the gateway (ADR 0009's plan):** no local copy while the cloud is on, and basic auth configured twice, in two frameworks.
- **One configuration file with the cloud exporter always defined:** the collector validates every defined component, so the empty endpoint fails the start when the cloud is off; gating with a placeholder endpoint would keep a dead exporter in every run.
- **A wrapper script that picks the files:** the image has no shell, and a script on the host is one more thing for the launcher tests and `shellcheck` to cover, for what Compose interpolation already does.
- **`env_file:` in the override instead of `--env-file`:** the values would reach the container, but Compose interpolation cannot see them, so the `:?` guard would not work and an empty token would surface only as 401s in the log.
- **Grafana Alloy instead of the upstream collector:** same pipeline model, but a second configuration language (River) and a product name in the stack for a job the upstream collector does.

## Consequences

- The local observability stack gains one container: 124 MiB measured under the test traffic of 2026-12-07, within its 256 MiB limit; `otel-lgtm` keeps its 2 GB limit.
- The OTLP path is now service → collector → the collector inside `otel-lgtm` → Tempo, Loki and Prometheus. A failure on the way shows in the collector's metrics on 8888.
- A container started from the previous version of the compose file still publishes 4318; `up -d` with this file recreates it.
- With the cloud on, the token is in the collector's environment: `docker inspect otelcol` and `docker compose config` print it.
- Turning the cloud on needs only the three values in `infra/observability/.env` and the override; turning it off is the same `up -d` without the override.
- Active series in Grafana Cloud are not measured yet; they will be, once the stack exists, against the free tier's limits. Locally the two services made 469 series in Prometheus.

## Amendment (2026-12-09): the stack exists, and the active series are measured

- The stack was created on the free tier (a new account starts on a 14-day trial), in `sa-east-1`. Its token lives in the 1Password vault Dev as `grafana-cloud - token otlp vortex`; the token made by the stack's OpenTelemetry setup also carries `profiles:write`, `fleet-management:read` and `stacks:read` and has no expiry.
- Measured with the light mode and the traffic of `data/scripts/seed-api.sh` plus 60 authenticated reads: both exporters sent the same 1029 spans, 1091 metric points and 48 log records, none failed. Grafana Cloud held 576 active series (363 for the application service, 213 for the authorization service), against 475 in the local Prometheus for the same traffic; the cloud adds `target_info` and resource attributes as labels. Under 6% of the free tier's 10k, so the collector drops nothing.
- Collector 0.166 logs `"basicauth" alias is deprecated; use "basic_auth" instead`, so the extension is now `basic_auth/grafana-cloud`. The extension's code and documentation keep the `basicauthextension` name.

## References

- OpenTelemetry Collector, *Configuration*: https://opentelemetry.io/docs/collector/configuration/
- Basic authenticator extension: https://github.com/open-telemetry/opentelemetry-collector-contrib/tree/main/extension/basicauthextension
- Memory limiter processor: https://github.com/open-telemetry/opentelemetry-collector/tree/main/processor/memorylimiterprocessor
- Grafana Cloud, *Send data using OpenTelemetry Protocol (OTLP)*: https://grafana.com/docs/grafana-cloud/send-data/otlp/send-data-otlp/
- Compose, *Interpolation* (`${VAR:?error}`): https://docs.docker.com/reference/compose-file/interpolation/
