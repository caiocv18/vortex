# Amazon SNS and SQS

The cloud runs without Kafka. The application service publishes its business events to Amazon SNS. The consumers read them from Amazon SQS queues subscribed to the topic. Both services use Spring Cloud AWS 4.2.1 on the AWS SDK v2. The decision is [ADR 0018](../../docs/adr/0018-events-through-sns-and-sqs-in-the-cloud.md).

```
application service ──sns:Publish──▶ vortex-events (SNS)
                                          │ eventType = MOVIMENTO_ESTOQUE, raw delivery
                                          ▼
                              vortex-alerting-movimentos (SQS) ──▶ alerting service
                                          │ 3rd receive without delete
                                          ▼
                              vortex-alerting-movimentos-dlq

application service ──sqs:SendMessage──▶ vortex-notificacao-estoque-queue, vortex-auditoria-queue
                                          (each with its own DLQ, read by the application service)
```

## Profiles

| Service | Profile | What it turns on |
|---|---|---|
| Application service | `sqs` | `message.broker.type=sns`: every event (movement, product, alert, audit) goes to the topic in `VORTEX_SNS_TOPICO_EVENTOS`, with `eventType` as a message attribute. Also the SQS producer and the listeners of its own queues |
| Alerting service | `sqs` | `MovimentoSqsListener` on `ALERTING_SQS_FILA` (default `vortex-alerting-movimentos`) |

Both set `spring.cloud.aws.sqs.queue-not-found-strategy=fail`: Terraform creates every queue, and a missing one stops the service instead of creating a queue outside Terraform. Credentials follow the AWS SDK v2 default chain. The region does not: both services take it from `AWS_REGION`, `us-east-1` by default, and never read the one of a profile or of the instance.

- **Locally**, export a session with `aws configure export-credentials --profile turnward --format env` before starting each service. Those credentials last 15 minutes and the Java SDK does not renew them: past that, the listener logs "Error polling for messages in queue ..." every 10 seconds, until a fresh export and a restart. For a long test, AWS documents [a profile with `credential_process`](https://docs.aws.amazon.com/cli/latest/userguide/cli-configure-sign-in.html#cli-configure-sign-in-cached-credentials), which gets fresh credentials from the CLI. Nobody has tried it with these services.
- **On the demo instance**, from the instance role. It has the permissions (`messaging.tf`), but the instance metadata answers with a hop limit of 1, so a container on a bridge network cannot reach the role's credentials ([ADR 0006](../../docs/adr/0006-on-demand-demo-instance-behind-session-manager.md)). `infra/cloud/compose.yml` therefore runs the two services that call AWS on the host's network. The hop limit stays at 1: at 2, every container could read the role, the parameters it may read included. Nothing has run on the instance yet: `scripts/test-cloud-stack.sh` runs both services with the `sqs` profile against a stand-in SNS and SQS.
- **Without credentials neither service starts** with the `sqs` profile. Each listener looks its queue up while the service starts, so the service stops with `Unable to load credentials from any of the providers in the chain`. In `infra/cloud/compose.yml` Docker then starts it again, in a loop: `app` and `alerting` had restarted three times each after 200 seconds on a machine without credentials. Meanwhile sign-in keeps working and every other route of the gateway answers 502.

## Delivery rules

- **Raw delivery:** the queue holds the event's own JSON, the same the Kafka listeners read. Nothing unwraps an SNS envelope.
- **Filter policy:** the alerting queue receives `MOVIMENTO_ESTOQUE` only. A new consumer gets its own queue and subscription, never a share of another queue, because SQS gives each message to one consumer.
- **Dead letter queue:** the alerting listener throws on an invalid payload and on a database failure. The container deletes a message only when the listener returns, so the message comes back. After the third failed receive it moves to the DLQ, kept for 14 days.
- **One message at a time:** the alerting listener runs with `maxConcurrentMessages = 1` and `maxMessagesPerPoll = 1`. Its cooldown and withdrawal history assume one thread per product ([ADR 0017](../../docs/adr/0017-unusual-withdrawals-and-alert-delivery-from-the-database.md)).
- **Only the topic writes to the alerting queue:** its queue policy allows `sqs:SendMessage` from the SNS service with the topic as `aws:SourceArn`.

## Infrastructure

`infra/terraform/demo/messaging.tf` creates the topic (SSE with `alias/aws/sns`), the queues and DLQs (SSE-SQS), the subscription and the instance role's policy. The policy allows `sns:Publish` on the topic and the queue actions on these queues only. Outputs: `sns_topico_eventos_arn`, `alerting_fila_url`, `alerting_dlq_url`.

SNS and SQS bill per request, inside the free tier, and cost nothing while idle.

## Asynchronous movements

`SQS_PROCESSAMENTO_ASSINCRONO_ENABLED=true` sends movement commands to `vortex-movimento-estoque-queue` instead of writing them in the request. It is off by default and not part of the cloud setup. Its consumer writes the movement and publishes the same events as a synchronous one: the movement with the stock before it, the stock alert and the audit event. So the alerting service sees it too.

The consumer throws on every failure, a shortage and a missing product included, so the message comes back. The queue keeps no order: the entry that covers an exit may arrive after it. After the third failed receive the message moves to `vortex-movimento-estoque-dlq`. The reason stays in the log of the application service, next to the `operationId` of the message. When the failure comes from outside the consumer, as with the database down, the line only has the `MessageId` of SQS, which the DLQ keeps. Whoever sent the movement got a 201 and is not told.

SQS delivers at least once, so a message may come back after it worked. The consumer records each `operationId` in `operacao_processada`, in the transaction of the movement, and a repeated message ends without writing or publishing anything. A message without an `operationId` goes to the DLQ.

The events leave before the commit, as in the synchronous path. If the commit then fails, an event goes out for a movement that does not exist, and the next delivery publishes another one, with another movement id. The amendment of [ADR 0018](../../docs/adr/0018-events-through-sns-and-sqs-in-the-cloud.md) says why the opposite order would be worse.
