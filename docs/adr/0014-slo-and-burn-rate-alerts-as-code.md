# 14. Dashboards, a seven-day SLO and burn rate alerts as code

- **Status:** Accepted
- **Date:** 2026-12-10

## Context

[ADR 0009](0009-native-opentelemetry-without-an-agent.md) and [ADR 0012](0012-opentelemetry-collector-in-front-with-grafana-cloud-on-demand.md) put the metrics of both backends in the Prometheus of `otel-lgtm` and, on request, in Grafana Cloud. Nothing read them yet: no dashboard, no objective, no alert. The incident agent of Turnward starts from an alert of this project, and its web adapter takes the Alertmanager-shaped POST that a Grafana webhook contact point sends.

Facts that shaped this decision, as of 2026-12-10:

- Both services export `http.server.requests` as `http_server_requests_milliseconds_{count,sum,bucket}` with the labels `uri`, `status`, `outcome` and `method` (the application service adds `exception` and `error`). The service is in `job`. Without a distribution setting the histogram carries only the `le="+Inf"` bucket, so there is no percentile and no latency SLI.
- After the N+1 fix ([docs/performance/n-plus-one.md](../performance/n-plus-one.md)), the p95 of the profit report is 92 to 234 ms and that of the report by type 35 to 95 ms; before it, 6,338 to 8,330 ms and 390 to 547 ms.
- `grafana/otel-lgtm:0.41.0` ships Grafana 13.3.0, provisions from `/otel-lgtm/grafana/conf/provisioning/`, names its Prometheus data source with the UID `prometheus`, and keeps its own dashboards in `provisioning/dashboards/grafana-dashboards.yaml`. Grafana Cloud names it `grafanacloud-prom`.
- Grafana Cloud's free tier keeps metrics for 14 days and allows 10k active series; the two services used 576 on 2026-12-09.
- The application service answers 500 for an unknown route and for a missing required parameter. Until that is fixed, those requests count as server errors.
- The demo sleeps most of the time: without traffic there is no series to evaluate.

## Decision

- **Buckets only at the objective's edges:** `management.metrics.distribution.slo.http.server.requests=100ms,300ms,500ms,1s` in the application service. The `le="300"` bucket makes the latency SLI an exact ratio of counters, and the four buckets give an approximate p95 and p99 through `histogram_quantile`. `HttpServerRequestsSloBucketsTest` fails without the property, because the rules would only see no data and stay quiet.
- **Objectives:** over 7 days, for each of the two report endpoints of the application service (`uri` `/api/relatorios/lucro-por-produto` and `/api/relatorios/produtos-por-tipo`): availability 99.5% (no 5xx) and latency 95% under 300 ms. Seven days because the free tier's 14-day retention must hold the whole window; per endpoint because the profit report gets a twentieth of the traffic of the other, so a service-wide ratio would hide it. The k6 threshold stays at 500 ms: it guards against regression in one run, while the SLO is the promise over a week.
- **Alerts:** two multi-window burn rate rules (1 h and 5 min, both above 14.4, `for: 1m`) and one p95 rule (above 300 ms for 5 min), grouped by `uri`, with `noDataState: OK` and `execErrState: OK`. The contact point is a webhook whose URL comes from `VORTEX_ALERT_WEBHOOK_URL`, default `http://host.docker.internal:9095/grafana` (an echo on the host, reached through `extra_hosts: host-gateway`).
- **Everything as files:** dashboards in `infra/observability/grafana/dashboards` (fixed `uid`, no `id`, data source through a `datasource` variable), their provider in `infra/observability/grafana/provisioning/dashboards/vortex.yaml`, rules, contact point and policy in `infra/observability/grafana/alerting`. The Compose file mounts them file by file, or into a new folder, so the image's data sources and dashboards stay.
- **Grafana Cloud:** the same dashboard JSON is imported through the interface. Rules and contact point stay local for now: the policy file replaces the whole notification tree, and the webhook only makes sense once Turnward is published.
- **The real payload is the contract:** the body the echo received when a rule fired under k6 against the commit before the fix is versioned as `docs/observability/alert-webhook-sample.json`, and the matching resolution as `alert-webhook-sample-resolved.json`.

## Alternatives considered

- **`percentiles-histogram` on `http.server.requests`:** precise percentiles, but about 70 buckets per route and status, and 300 ms would fall between two of them.
- **A one-day or 30-day window:** 30 days does not fit the free tier's retention, and one day makes the budget too small to read on a demo that runs a few hours a week.
- **Count the client errors out of the SLO by status or exception:** hides the 500 the handler should not give in the rule, where nobody looks. The fix belongs in the handler.
- **Rules created in the Grafana Cloud interface:** they die with the account and drift from the local ones.

## Consequences

- `up -d` of the observability Compose file brings the three dashboards and the three rules with no manual step; the API at `/api/v1/provisioning/alert-rules` shows them.
- Measured on 2026-12-10: under k6 against `bbe9b8a` (the parent of the fix) the latency burn rate rule fired for both reports at 20x and the p95 rule followed; under the same load on the fixed code both resolved and nothing new fired, and the availability rule stayed `Normal (NoData)`.
- The SLO only counts time with data: `otel-lgtm` loses everything on `down`, and in the cloud the EC2 is off most of the time.
- The authorization service exports only the `+Inf` bucket, so its RED row shows rate and errors but no percentile.
- The p95 is coarse: above 1 s it reads 1000.
- Until the `GlobalExceptionHandler` answers 400 for a missing `tipoProdutoId`, such a call spends the availability budget of the report by type.

## References

- [docs/observability/README.md](../observability/README.md)
- Google SRE Workbook, "Alerting on SLOs" (multi-window, multi-burn-rate alerts)
- Grafana documentation, "Provision alerting resources" and "Webhook notifier"
