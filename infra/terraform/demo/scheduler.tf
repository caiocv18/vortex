# Stops a demo that somebody forgot to turn off, every day at 03:00 in São Paulo (ADR 0006,
# amendment of 2026-12-29). It never terminates: the instance keeps its disks and its IPv6
# address, and a start brings the demo back. It does not depend on the /api route.

data "aws_iam_policy_document" "assume_scheduler" {
  count = var.demo_enabled ? 1 : 0

  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["scheduler.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [data.aws_caller_identity.current.account_id]
    }

    # The ARN of the group and never of the schedule, which AWS does not accept here
    condition {
      test     = "StringEquals"
      variable = "aws:SourceArn"
      values   = ["arn:${data.aws_partition.current.partition}:scheduler:${data.aws_region.current.region}:${data.aws_caller_identity.current.account_id}:schedule-group/default"]
    }
  }
}

data "aws_iam_policy_document" "nightly_stop" {
  count = var.demo_enabled ? 1 : 0

  statement {
    effect    = "Allow"
    actions   = ["ec2:StopInstances"]
    resources = [aws_instance.demo[0].arn]
  }
}

resource "aws_iam_role" "nightly_stop" {
  count = var.demo_enabled ? 1 : 0

  name               = "vortex-demo-nightly-stop"
  description        = "Lets EventBridge Scheduler stop the demo instance"
  assume_role_policy = data.aws_iam_policy_document.assume_scheduler[0].json
}

resource "aws_iam_role_policy" "nightly_stop" {
  count = var.demo_enabled ? 1 : 0

  name   = "stop-the-demo-instance"
  role   = aws_iam_role.nightly_stop[0].id
  policy = data.aws_iam_policy_document.nightly_stop[0].json
}

resource "aws_scheduler_schedule" "nightly_stop" {
  #checkov:skip=CKV_AWS_297:A customer managed KMS key costs US$ 1/month, and the schedule holds nothing but an instance id
  count = var.demo_enabled ? 1 : 0

  name        = "vortex-demo-nightly-stop"
  description = "Stops the demo instance"
  state       = "ENABLED"

  # An hour before the first snapshot of the day (backup.tf), which then reads a disk at rest
  schedule_expression          = "cron(0 3 * * ? *)"
  schedule_expression_timezone = "America/Sao_Paulo"

  flexible_time_window {
    mode = "OFF"
  }

  target {
    arn      = "arn:${data.aws_partition.current.partition}:scheduler:::aws-sdk:ec2:stopInstances"
    role_arn = aws_iam_role.nightly_stop[0].arn
    input    = jsonencode({ InstanceIds = [aws_instance.demo[0].id] })

    # The defaults are 185 attempts in 24 hours, so a late one could stop a demo started in the morning
    retry_policy {
      maximum_event_age_in_seconds = 3600
      maximum_retry_attempts       = 10
    }
  }

  depends_on = [aws_iam_role_policy.nightly_stop]
}
