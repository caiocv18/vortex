# 17. Unusual withdrawals, and alerts delivered to a webhook from the database

- **Status:** Accepted
- **Date:** 2026-12-21

## Context

Turnward's agents start a turn from an alert: the replenishment agent from a product running low, the incident agent from a movement that does not look like the others. Turnward already takes Alertmanager (version 4) and Grafana payloads at `/webhooks/alertmanager` and `/webhooks/grafana`, and a redelivery lands on the turn it already opened.

Facts that shaped this decision, as of 2026-12-21:

- The alerting service ([ADR 0013](0013-stock-alerts-in-a-kotlin-service.md)) stores low and out of stock alerts and publishes nothing.
- The application service's own fixed alert still goes to `vortex.alertas.estoque`, so a consumer of that topic would see two sources of the same fact.
- The movement event already carries `tipoMovimentacao` and `quantidadeMovimentada`.
- Turnward derives the turn from the tenant, a fingerprint of the labels and `startsAt`. The same labels and the same instant are the same turn.
- Turnward's webhook takes no credential yet.
- The cloud demo will use SQS, which this service does not consume.

## Decision

- **An unusual withdrawal** is one above the mean of the product's latest 30 withdrawals plus three standard deviations, with the deviation counted as at least one unit (`AvaliadorSaida`). The movement being judged is not part of its own history. With fewer than ten withdrawals the rule is silent. The window, the minimum and the factor are properties under `alerting.anomalia`.
- **The history is `movimento_processado`**, which gains the product and the units withdrawn. It is written in the transaction that already makes each movement count once, so a redelivery does not count twice either.
- **One movement can raise two alerts**: an unusual withdrawal that also empties the product. The unique key moves from the movement to the movement and level.
- **The alert row is the outbox.** It is born `PENDENTE` in the movement's transaction. A scheduled sender reads the oldest pending alerts every two seconds and posts each one to `alerting.webhook.url` (`ALERTING_WEBHOOK_URL`), outside any transaction. A 2xx answer marks it `ENVIADA`. A 4xx other than 408 and 429 marks it `RECUSADA`, because the same body will not be accepted later and would hold the queue behind it. Anything else, a redirect included, ends the round and leaves it pending. Delivery is at least once, and Turnward makes it idempotent.
- **`startsAt` is the stored `criado_em`**, read back from the database, and every number of the movement goes into the annotations. Every delivery of one alert then gives Turnward the same labels and the same instant.
- **One product at a time.** The cooldown and the history are a read followed by a write, with no lock. They hold because the application service keys every movement event by product (`produto-<id>`) and the listener runs one consumer thread: raising the concurrency or reading another topic without that key needs a lock per product first.
- **A cooldown of one hour per product and level** holds back the notification: an alert inside it is stored as `SUPRIMIDA` and still listed by the API.
- **Without a URL nothing is sent**: alerts are born `DESLIGADA` and no scheduler starts. That is the default.
- **Labels:** `alertname` (`EstoqueBaixo`, `EstoqueEsgotado` or `MovimentoAnomalo`), `tenant=vortex`, `agent` (`reposicao` for stock, `incidentes` for an unusual withdrawal), `severity` and `produtoId`.

## Alternatives considered

- **The rule in the application service**, as the plan first said. That service already publishes to SQS in the cloud, but a second rule there would compete with this service's alerts. Rejected: ADR 0013 made this service the owner of stock alerts.
- **Publishing to `vortex.alertas.estoque` and posting from a consumer with Resilience4j.** One more hop, a topic shared with the application service's fixed alerts, and retries kept in memory, lost on a restart. Rejected for the table that already holds the alert.
- **Resilience4j around the call.** The pending row already retries across restarts. A circuit breaker would only save calls every two seconds to a webhook that is down.
- **A z-score of the previous withdrawal or a median rule.** The mean and deviation of a fixed window are what the plan asked for, are easy to explain in an alert, and need no state beyond the history.

## Consequences

- The cloud stack (SQS) produces no alerts until this service consumes SQS too, and it would be a third JVM on the demo instance. Both are open in the plan's SQS and EC2 items.
- A product oscillating around its minimum raises one notification per hour at most; the rest are stored as `SUPRIMIDA`.
- An alert raised while Turnward is down waits as long as needed, with no expiry: a turn may open hours after the movement.
- The product description reaches the agent's prompt as an annotation. It is text typed by a user, so Turnward has to treat it as data (its item on delimiting tool and alert content).
- The webhook call has no credential. A token comes when Turnward's webhook takes one.
- Two instances of this service would both send the same alert. Turnward absorbs it; the log shows it twice.
- A webhook URL that answers 404 marks every alert `RECUSADA`: a wrong URL loses the alerts raised until it is fixed, and the error log says so.

## References

- [ADR 0013](0013-stock-alerts-in-a-kotlin-service.md)
- `backend/vortex-alerting-service/src/main/kotlin/br/com/vortex/alerting/domain/AvaliadorSaida.kt`, `notificacao/`
- Turnward pull request 11, "accept Alertmanager and Grafana alerts and read a turn back"
- Alertmanager webhook payload, version 4: https://prometheus.io/docs/alerting/latest/configuration/#webhook_config
