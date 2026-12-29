# Snapshots of the data volume (ADR 0006, amendment of 2026-12-28), taken and expired by
# Data Lifecycle Manager (DLM). How to restore one: docs/runbooks/restore-demo-data.md.

data "aws_iam_policy_document" "assume_dlm" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["dlm.amazonaws.com"]
    }

    # AWS recommends both against a confused deputy: DLM may use the role only on behalf of
    # this account's policies. The policy's own ARN can't be named, because it needs the role first.
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [data.aws_caller_identity.current.account_id]
    }

    condition {
      test     = "ArnLike"
      variable = "aws:SourceArn"
      values   = ["arn:${data.aws_partition.current.partition}:dlm:${data.aws_region.current.region}:${data.aws_caller_identity.current.account_id}:policy/*"]
    }
  }
}

resource "aws_iam_role" "snapshots" {
  name               = "vortex-demo-snapshots"
  description        = "Lets Data Lifecycle Manager snapshot the demo data volume"
  assume_role_policy = data.aws_iam_policy_document.assume_dlm.json
}

# The service's own policy, which AWS updates with it. A narrower one that misses a
# permission would stop the backup and say nothing. No KMS statement: the volume uses the
# aws/ebs key, whose key policy already lets the account's principals use it through EC2.
resource "aws_iam_role_policy_attachment" "snapshots" {
  role       = aws_iam_role.snapshots.name
  policy_arn = "arn:${data.aws_partition.current.partition}:iam::aws:policy/service-role/AWSDataLifecycleManagerServiceRole"
}

resource "aws_dlm_lifecycle_policy" "data" {
  description        = "Snapshots of the demo data volume every 12 hours"
  execution_role_arn = aws_iam_role.snapshots.arn
  state              = "ENABLED"

  policy_details {
    # The volume, not the instance, which does not exist while demo_enabled is false
    resource_types = ["VOLUME"]

    # Read from the volume, so the plan fails if the tag ever leaves it
    target_tags = {
      Backup = aws_ebs_volume.data.tags["Backup"]
    }

    schedule {
      name = "every 12 hours"

      # UTC: 04:00 and 16:00 in São Paulo, the first one an hour after the nightly stop
      # (scheduler.tf). DLM starts up to an hour late, so daily snapshots could be 25 hours
      # apart and miss an RPO of 24.
      create_rule {
        interval      = 12
        interval_unit = "HOURS"
        times         = ["07:00"]
      }

      # Seven days
      retain_rule {
        count = 14
      }

      copy_tags = true
    }
  }

  depends_on = [aws_iam_role_policy_attachment.snapshots]
}
