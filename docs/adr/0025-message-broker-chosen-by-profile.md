# 25. The message broker is chosen by profile

- **Status:** Accepted
- **Date:** 2026-12-28

## Context

This record is written after the fact. The factory entered the repository on 2025-07-04 (`0a59abb`). Its commit message gives one reason, flexibility to work with different brokers, and no document records what else was considered. The other reasons here are read from today's code and from the decisions that came later.

It covers the application service. The authorization service publishes its account events by a mechanism of its own, a Quarkus profile for Kafka or for RabbitMQ, and has none for the cloud.

Facts that frame the decision, as of 2026-12-28:

- The application service announces each stock movement when it is created, with the stock alert that it causes and an audit entry. Changing or deleting a movement announces nothing.
- Others work from the movements: the alerting service ([ADR 0013](0013-stock-alerts-in-a-kotlin-service.md)) and the data pipeline ([ADR 0008](0008-data-pipeline-on-google-cloud-with-pseudonymization.md)), which also takes the account events.
- The service does not have the same broker everywhere: Kafka or RabbitMQ in containers on a development machine, SNS and SQS in the cloud demo ([ADR 0018](0018-events-through-sns-and-sqs-in-the-cloud.md)), and none in most tests and in the lightest local run.
- It is one jar and one image for all these places, with the clients of every broker inside.

## Decision

- **Events leave through one interface, `MessageBrokerService`.** The code that publishes them never asks which broker is behind it.
- **`MessageBrokerFactory` picks the implementation once, at startup**, from `message.broker.type`: `kafka`, `rabbitmq`, `sns` or `none`. The `rabbitmq` and `sqs` profiles write their value (`rabbitmq` and `sns`), and the `kafka` profile turns on the default one.
- **No broker is a valid answer.** An implementation that does nothing takes the place and says that it is not available. `MovimentoEstoqueService` checks that once, before it builds any event, and skips them all.
- **Every broker carries the same event.** `AbstractMessageBrokerService` builds it once. Each producer only says whether it is on and where each kind of event goes: a topic and a key in Kafka, a routing key in RabbitMQ, one topic and an attribute in SNS.
- **A broker that is off opens no connection.** Its producer, its consumer and its configuration exist only with its property on, and `OptionalIntegrationsAutoConfigurationFilter` drops the auto-configuration that Spring Boot and Spring Cloud AWS would add for it.

## Alternatives considered

Weighed for this record.

- **One broker everywhere.** Less code and one behavior to know. With Kafka, the cloud demo would need a managed cluster or one more container on its small instance. With SNS and SQS, every local run would need an AWS account or an emulator.
- **Spring Cloud Stream.** The same idea ready-made, with binders for Kafka and RabbitMQ. Its reference lists none for SNS or SQS, as of 2026-12-28, and the partner binder for SNS that exists has an archived repository. The cloud would need code of its own beside it.
- **A condition at each place that publishes.** No interface and no factory, but every new broker would touch the business code.

## Consequences

- **A wrong configuration is quiet.** An unknown type is treated as `kafka`, and a broker whose property is off ends in the implementation that does nothing. Both leave only a warning in the log, and a normal run without a broker leaves the same one, because no profile writes `none`. Until ADR 0018 the factory had no broker for the cloud: no event left it, with only that warning to tell. In the `dev` profile, the MCP tool `status_filas` shows an administrator the broker in use.
- **The interface hides that brokers promise different things.** Kafka keeps the order of the movements of one product, which share a key; standard SNS and SQS do not. A consumer can only count on what all of them offer.
- The events of one process go to one broker, never to two. SQS has a second path, outside the factory: with `sqs.enabled` on, the service can also send movement commands, low stock notices and audit messages to queues of its own (ADR 0018).
- Not every consumer exists for every broker. The alerting service reads Kafka and SQS, so with RabbitMQ, or with none, it raises no alert.
- A new broker needs a producer that extends `AbstractMessageBrokerService`, a case in the factory, a gate in the filter and a profile. The business code does not change.
- The interface also has events for a product created, changed or deleted. No code publishes them yet, although ADR 0018 and the container diagram list product events.

## References

- `backend/vortex-application-service/.../factory/MessageBrokerFactory.java`
- `backend/vortex-application-service/.../service/MessageBrokerService.java`, `AbstractMessageBrokerService.java`, `MovimentoEstoqueService.java`
- `backend/vortex-application-service/.../config/OptionalIntegrationsAutoConfigurationFilter.java`
- Spring Cloud Stream, *Binder implementations*: https://github.com/spring-cloud/spring-cloud-stream/blob/main/docs/modules/ROOT/pages/binders.adoc
