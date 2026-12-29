# Plans the stack against a mocked provider: no credentials, no AWS account and nothing created.
mock_provider "aws" {
  # A mock fills computed attributes with random text. These are read while planning, as JSON,
  # as parts of an ARN and by the subnet's precondition. The account is AWS's example id.
  mock_data "aws_iam_policy_document" {
    defaults = {
      json = "{}"
    }
  }

  mock_data "aws_partition" {
    defaults = {
      partition = "aws"
    }
  }

  mock_data "aws_region" {
    defaults = {
      region = "us-east-1"
    }
  }

  mock_data "aws_caller_identity" {
    defaults = {
      account_id = "123456789012"
    }
  }

  mock_data "aws_ec2_instance_type_offerings" {
    defaults = {
      locations = ["use1-az1"]
    }
  }
}

run "snapshots_with_the_demo_off" {
  command = plan

  variables {
    demo_enabled = false
  }

  assert {
    condition     = length(aws_instance.demo) == 0
    error_message = "This run is about the time without an instance, and the plan has one."
  }

  assert {
    condition     = aws_dlm_lifecycle_policy.data.state == "ENABLED"
    error_message = "The snapshot policy is not enabled."
  }

  assert {
    condition     = join(",", aws_dlm_lifecycle_policy.data.policy_details[0].resource_types) == "VOLUME"
    error_message = "The policy must target volumes: an instance policy covers nothing while the demo is off."
  }

  assert {
    condition     = join(",", keys(aws_dlm_lifecycle_policy.data.policy_details[0].target_tags)) == "Backup"
    error_message = "The policy must target the Backup tag alone: DLM snapshots every volume that has any of its target tags."
  }

  assert {
    condition = alltrue([
      for key, value in aws_dlm_lifecycle_policy.data.policy_details[0].target_tags :
      lookup(aws_ebs_volume.data.tags, key, null) == value
    ])
    error_message = "The data volume does not carry the policy's target tag, so nothing would be snapshotted."
  }

  assert {
    condition = (
      aws_dlm_lifecycle_policy.data.policy_details[0].schedule[0].create_rule[0].interval == 12 &&
      aws_dlm_lifecycle_policy.data.policy_details[0].schedule[0].create_rule[0].interval_unit == "HOURS"
    )
    error_message = "The interval must be 12 hours: DLM starts up to an hour late, so daily snapshots can be 25 hours apart."
  }

  assert {
    condition     = join(",", aws_dlm_lifecycle_policy.data.policy_details[0].schedule[0].create_rule[0].times) == "07:00"
    error_message = "The schedule must start at 07:00 UTC, an hour after the nightly stop planned for 03:00 in São Paulo."
  }

  assert {
    condition     = aws_dlm_lifecycle_policy.data.policy_details[0].schedule[0].retain_rule[0].count == 14
    error_message = "The policy must keep 14 snapshots, which is seven days."
  }

  assert {
    condition     = aws_dlm_lifecycle_policy.data.policy_details[0].schedule[0].copy_tags
    error_message = "The snapshots must carry the volume's tags: the restore runbook finds them by tag."
  }

  assert {
    condition     = one(one(data.aws_iam_policy_document.assume_dlm.statement).principals).identifiers == toset(["dlm.amazonaws.com"])
    error_message = "Only Data Lifecycle Manager may assume the snapshot role."
  }

  assert {
    condition = {
      for item in one(data.aws_iam_policy_document.assume_dlm.statement).condition :
      item.variable => "${item.test} ${join(",", item.values)}"
      } == {
      "aws:SourceAccount" = "StringEquals 123456789012"
      "aws:SourceArn"     = "ArnLike arn:aws:dlm:us-east-1:123456789012:policy/*"
    }
    error_message = "The snapshot role must be tied to the lifecycle policies of this account and Region, or DLM either cannot assume it or can do so for someone else."
  }

  assert {
    condition     = aws_iam_role_policy_attachment.snapshots.policy_arn == "arn:aws:iam::aws:policy/service-role/AWSDataLifecycleManagerServiceRole"
    error_message = "The snapshot role does not have the service's managed policy."
  }
}

run "the_same_policy_with_the_demo_on" {
  command = plan

  variables {
    demo_enabled = true
  }

  assert {
    condition     = length(aws_instance.demo) == 1 && length(aws_volume_attachment.data) == 1
    error_message = "This run is about a running demo, and the plan has no instance."
  }

  assert {
    condition     = join(",", aws_dlm_lifecycle_policy.data.policy_details[0].resource_types) == "VOLUME"
    error_message = "Turning the demo on must not change what the policy targets."
  }
}
