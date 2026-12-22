# Cloud messaging (ADR 0018). The application service publishes every business event to one
# SNS topic, with the event type as a message attribute. Each consumer owns an SQS queue
# subscribed to the topic with a filter policy and raw delivery, so the queue holds the
# event's own JSON, the same the Kafka listeners read. The app's notification and audit
# queues stay as they were: it sends to them directly and reads them itself.
#
# None of this costs anything while idle: SNS and SQS bill per request, inside the free tier.

locals {
  # A message received this many times without being deleted moves to the dead letter
  # queue: the listener throws on an invalid payload and on a database failure.
  max_receive_count = 3

  # Queues the application service sends to and reads from in the sqs profile, by the
  # names its application.properties already uses.
  app_queues = {
    # Commands of the asynchronous mode: the app listens to it whenever the sqs profile is on,
    # even with the mode off, and stops at startup if it is missing (queue-not-found-strategy=fail)
    movimento   = "vortex-movimento-estoque-queue"
    notificacao = "vortex-notificacao-estoque-queue"
    auditoria   = "vortex-auditoria-queue"
  }
}

resource "aws_sns_topic" "eventos" {
  name              = "vortex-events"
  kms_master_key_id = "alias/aws/sns"
}

resource "aws_sqs_queue" "alerting_dlq" {
  name                      = "vortex-alerting-movimentos-dlq"
  message_retention_seconds = 1209600 # 14 days, the maximum, to inspect what failed
  sqs_managed_sse_enabled   = true
}

resource "aws_sqs_queue" "alerting" {
  name                    = "vortex-alerting-movimentos"
  sqs_managed_sse_enabled = true
  # Longer than a delivery to the webhook and a database write: a message being processed
  # must not reappear to the same single consumer
  visibility_timeout_seconds = 60
  receive_wait_time_seconds  = 20 # long polling: fewer empty receives

  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.alerting_dlq.arn
    maxReceiveCount     = local.max_receive_count
  })
}

resource "aws_sqs_queue" "app_dlq" {
  for_each                  = local.app_queues
  name                      = "${trimsuffix(each.value, "-queue")}-dlq"
  message_retention_seconds = 1209600
  sqs_managed_sse_enabled   = true
}

resource "aws_sqs_queue" "app" {
  for_each                  = local.app_queues
  name                      = each.value
  sqs_managed_sse_enabled   = true
  receive_wait_time_seconds = 20

  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.app_dlq[each.key].arn
    maxReceiveCount     = local.max_receive_count
  })
}

# Only the topic may write to the alerting queue: SNS delivers with its service
# principal, so the queue policy names the topic as the source.
data "aws_iam_policy_document" "alerting_queue" {
  statement {
    sid       = "OnlyTheEventsTopic"
    actions   = ["sqs:SendMessage"]
    resources = [aws_sqs_queue.alerting.arn]

    principals {
      type        = "Service"
      identifiers = ["sns.amazonaws.com"]
    }

    condition {
      test     = "ArnEquals"
      variable = "aws:SourceArn"
      values   = [aws_sns_topic.eventos.arn]
    }
  }
}

resource "aws_sqs_queue_policy" "alerting" {
  queue_url = aws_sqs_queue.alerting.id
  policy    = data.aws_iam_policy_document.alerting_queue.json
}

resource "aws_sns_topic_subscription" "alerting" {
  topic_arn            = aws_sns_topic.eventos.arn
  protocol             = "sqs"
  endpoint             = aws_sqs_queue.alerting.arn
  raw_message_delivery = true
  # The alerting service needs the stock movements only
  filter_policy = jsonencode({ eventType = ["MOVIMENTO_ESTOQUE"] })

  depends_on = [aws_sqs_queue_policy.alerting]
}

# What the instance may do with the messaging above, and nothing else: publish to the
# topic, and send, read and delete on the queues the two services use.
data "aws_iam_policy_document" "messaging" {
  statement {
    sid       = "PublishEvents"
    actions   = ["sns:Publish"]
    resources = [aws_sns_topic.eventos.arn]
  }

  statement {
    sid = "UseTheQueues"
    actions = [
      "sqs:SendMessage",
      "sqs:ReceiveMessage",
      "sqs:DeleteMessage",
      "sqs:ChangeMessageVisibility",
      "sqs:GetQueueUrl",
      "sqs:GetQueueAttributes",
    ]
    resources = concat([aws_sqs_queue.alerting.arn], [for q in aws_sqs_queue.app : q.arn])
  }
}

resource "aws_iam_role_policy" "messaging" {
  name   = "messaging"
  role   = aws_iam_role.demo.id
  policy = data.aws_iam_policy_document.messaging.json
}
