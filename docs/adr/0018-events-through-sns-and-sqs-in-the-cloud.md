# 18. Events through SNS and SQS in the cloud

- **Status:** Accepted
- **Date:** 2026-12-21

## Context

The cloud demo runs without Kafka: the `sqs` profile replaces it ([ADR 0006](0006-on-demand-demo-instance-behind-session-manager.md)). The alerting service of [ADR 0013](0013-stock-alerts-in-a-kotlin-service.md) and [ADR 0017](0017-unusual-withdrawals-and-alert-delivery-from-the-database.md) has to see every stock movement there too.

Facts that shaped this decision, as of 2026-12-21:

- `MessageBrokerFactory` knew `kafka`, `rabbitmq` and `none`. With the `sqs` profile every business event went to the no-op broker: the cloud published no movement at all.
- The `sqs` profile only sent movement commands of the asynchronous mode, a low stock notification and audit messages, each to its own queue.
- An SQS message goes to one consumer: whoever deletes it takes it from everyone else.
- The Spring Cloud AWS listener processes ten messages at once by default, and creates a queue that does not exist.
- The alerting service's cooldown and withdrawal history are a read followed by a write, safe with one thread per product only.

## Decision

- **One SNS topic, `vortex-events`, for every business event**, published by `SnsProducerService`. It extends `AbstractMessageBrokerService` like the Kafka producer, so the events are the same objects and the same JSON. The `eventType` goes as a message attribute. The `sqs` profile sets `message.broker.type=sns`.
- **One SQS queue per consumer, subscribed with a filter policy and raw delivery.** For now the only subscriber is `vortex-alerting-movimentos`, filtered to `MOVIMENTO_ESTOQUE`. The application service does not consume its own events in the cloud: its handlers there only log.
- **The alerting service reads the queue with `@SqsListener`**, one message per poll and one at a time, through the same parsing and the same exactly-once processing as the Kafka listener.
- **Nothing is dropped:** an invalid payload throws, like a database failure. The message comes back and moves to the dead letter queue on its third receive. On Kafka, the same payload is logged and acknowledged, because a stuck partition would block every later movement; a queue has no such order.
- **Queues are never created by the services** (`queue-not-found-strategy=fail`). Terraform creates them in the demo stack, with SSE, a 14-day DLQ, and a queue policy that only the topic can write through. The instance role may publish to the topic and use these queues only.

## Alternatives considered

- **The application service sending each event to every consumer's queue.** One less resource, but the producer would have to know each consumer and send N times.
- **One queue shared by the two services.** Each message would reach only one of them.
- **The SNS envelope, unwrapped by each consumer.** It shows the topic and the SNS message id, at the cost of parsing code in each consumer and a second JSON shape for the same event.
- **Dropping an invalid payload, as on Kafka.** The DLQ keeps it for inspection at no cost, and proves the redrive.
- **The AWS SDK directly in the Kotlin service.** Less dependency, more code for visibility, deletion and shutdown. Spring Cloud AWS 4.2.1 already runs on Boot 4.2 in the application service.

## Consequences

- The cloud now publishes products, alerts and audit events too, with no subscriber yet. SNS bills the publish requests, inside the free tier.
- A new consumer needs a queue, a subscription with its filter and an entry in the instance role's policy, all in `infra/terraform/demo/messaging.tf`.
- Standard SNS and SQS do not keep the order of the movements of one product. The alerting service's history may see two withdrawals in a different order than they happened; the stock rule reads each movement's own before and after values and is not affected.
- One message at a time limits the alerting service to the rate of its database writes, far above the demo's traffic.
- The asynchronous mode still writes a movement without publishing its event. It stays off and outside this decision.
- The application service's AWS auto-configurations turn on with `sns.enabled` as well as `sqs.enabled`.

## Amendment (2026-12-28): the asynchronous mode publishes its events

The consumer of `vortex-movimento-estoque-queue` now publishes what the synchronous path publishes: the movement with the stock before it and the user of the message, the stock alert and the audit event. Both paths call `MovimentoEstoqueService.publicarMovimentoCriado`, so the limits of the stock alerts (0, 5 and 10) are in one place. The mode is still off by default. The low stock notification and the audit message that go to the application's own queues did not change.

- **Delivery is at least once.** One message may publish its events more than once, for the reason below. A message that comes back after its commit is a repeated one ([ADR 0016](0016-idempotent-replenishment-and-an-api-key-for-the-mcp-server.md)) and publishes nothing.
- **The event leaves before the commit**, as in the synchronous path. A slow broker therefore holds the product's row lock in the consumer too.
- **If the commit fails after the publication, an event goes out for a movement that does not exist.** The message comes back, and the new attempt publishes another event with another movement id. The alerting service recognizes a repeated movement by that id, so it does not match the second event to the first: both count in its alerts and in its withdrawal history.
- **Publishing after the commit would be worse.** If the process died between the two, the `operationId` would already be recorded. The message would come back, be discarded as a repeated one, and the event would be lost for good. An extra event is the smaller problem.
- **The exception is a publication that the broker refuses.** It is only logged, in both paths: the movement stays, and its event is lost. An outbox table, like the one the alerting service has for its notifications ([ADR 0017](0017-unusual-withdrawals-and-alert-delivery-from-the-database.md)), would close this gap and the one of the failed commit. It is not decided.

## References

- `backend/vortex-application-service/.../service/SnsProducerService.java`, `factory/MessageBrokerFactory.java`
- `backend/vortex-application-service/.../service/SqsConsumerService.java`, `service/MovimentoEstoqueService.java`
- `backend/vortex-alerting-service/.../evento/MovimentoSqsListener.kt`
- `infra/terraform/demo/messaging.tf`, `infra/docs/README-SQS.md`
- Spring Cloud AWS 4.2.1 reference, "SNS integration" and "SQS integration"
- Amazon SNS, "Amazon SNS raw message delivery" and "Amazon SNS message filtering"
