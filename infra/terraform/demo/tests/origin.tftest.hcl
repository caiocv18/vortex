# The name CloudFront reaches the instance by, who may come in, and the nightly stop. Same mocks as in
# backup.tftest.hcl, plus an instance whose address and ids are known while planning.
mock_provider "aws" {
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

  mock_data "aws_route53_zone" {
    defaults = {
      zone_id = "Z0123456789EXAMPLE"
    }
  }

  mock_resource "aws_instance" {
    override_during = plan
    defaults = {
      id             = "i-0123456789abcdef0"
      arn            = "arn:aws:ec2:us-east-1:123456789012:instance/i-0123456789abcdef0"
      ipv6_addresses = ["2001:db8::10"]
    }
  }

  mock_resource "aws_iam_role" {
    override_during = plan
    defaults = {
      id  = "mocked-role"
      arn = "arn:aws:iam::123456789012:role/mocked-role"
    }
  }
}

run "neither_with_the_demo_off" {
  command = plan

  variables {
    demo_enabled = false
  }

  assert {
    condition     = length(data.aws_route53_zone.primary) == 0 && length(aws_route53_record.origin) == 0
    error_message = "Without an instance there is no address to publish, and nothing to read about the zone."
  }

  assert {
    condition = (
      length(aws_scheduler_schedule.nightly_stop) == 0 &&
      length(aws_iam_role.nightly_stop) == 0 &&
      length(aws_iam_role_policy.nightly_stop) == 0
    )
    error_message = "Without an instance there is nothing to stop, and no role that could stop one."
  }
}

run "the_origin_name_follows_the_instance" {
  command = plan

  variables {
    demo_enabled = true
  }

  assert {
    condition = (
      one(aws_route53_record.origin).name == "origin.caiocv.dev" &&
      one(aws_route53_record.origin).type == "AAAA" &&
      one(aws_route53_record.origin).zone_id == "Z0123456789EXAMPLE"
    )
    error_message = "The record must be the AAAA of origin.<domain> in the public zone: the site stack looks for that name, over IPv6."
  }

  assert {
    condition     = one(aws_route53_record.origin).records == toset(["2001:db8::10"])
    error_message = "The record must hold the instance's own IPv6 address."
  }

  assert {
    condition     = one(aws_route53_record.origin).ttl == 60
    error_message = "The address changes on every launch, so the record must expire within a minute."
  }
}

# checkov lets both of these pass (tried on 2026-12-29): 443 open to the world, where it does catch 22, and a queue
# policy open to everyone. A rule or a policy added in another resource needs its own assertion.
run "nobody_else_comes_in" {
  command = plan

  assert {
    condition = alltrue([
      for rule in [aws_vpc_security_group_ingress_rule.https_from_cloudfront_ipv4, aws_vpc_security_group_ingress_rule.https_from_cloudfront_ipv6] :
      rule.prefix_list_id != null && rule.cidr_ipv4 == null && rule.cidr_ipv6 == null
    ])
    error_message = "Only CloudFront's prefix lists may reach the instance, never a range of addresses."
  }

  assert {
    condition     = one(one(data.aws_iam_policy_document.alerting_queue.statement).principals).identifiers == toset(["sns.amazonaws.com"])
    error_message = "Only SNS may write to the alerting queue."
  }
}

run "the_nightly_stop" {
  command = plan

  variables {
    demo_enabled = true
  }

  assert {
    condition = (
      one(aws_scheduler_schedule.nightly_stop).schedule_expression == "cron(0 3 * * ? *)" &&
      one(aws_scheduler_schedule.nightly_stop).schedule_expression_timezone == "America/Sao_Paulo" &&
      one(aws_scheduler_schedule.nightly_stop).state == "ENABLED" &&
      one(one(aws_scheduler_schedule.nightly_stop).flexible_time_window).mode == "OFF"
    )
    error_message = "The stop must come every day at 03:00 in São Paulo, an hour before the snapshot of 07:00 UTC."
  }

  assert {
    condition     = one(one(aws_scheduler_schedule.nightly_stop).target).arn == "arn:aws:scheduler:::aws-sdk:ec2:stopInstances"
    error_message = "The schedule must stop the instance, never terminate it."
  }

  assert {
    condition     = jsondecode(one(one(aws_scheduler_schedule.nightly_stop).target).input) == { InstanceIds = ["i-0123456789abcdef0"] }
    error_message = "The request must name the demo instance and nothing else."
  }

  assert {
    condition = (
      one(one(one(aws_scheduler_schedule.nightly_stop).target).retry_policy).maximum_event_age_in_seconds <= 3600 &&
      one(one(one(aws_scheduler_schedule.nightly_stop).target).retry_policy).maximum_retry_attempts > 0
    )
    error_message = "A stop that failed must be tried again, but never past 04:00: by default the retries go on for a day and could stop a demo in use."
  }

  assert {
    condition = [
      for statement in one(data.aws_iam_policy_document.nightly_stop).statement :
      "${statement.effect} ${join(",", statement.actions)} ${join(",", statement.resources)}"
    ] == ["Allow ec2:StopInstances arn:aws:ec2:us-east-1:123456789012:instance/i-0123456789abcdef0"]
    error_message = "The role may stop this instance and do nothing else."
  }

  assert {
    condition     = one(one(one(data.aws_iam_policy_document.assume_scheduler).statement).principals).identifiers == toset(["scheduler.amazonaws.com"])
    error_message = "Only EventBridge Scheduler may assume the role."
  }

  assert {
    condition = {
      for item in one(one(data.aws_iam_policy_document.assume_scheduler).statement).condition :
      item.variable => "${item.test} ${join(",", item.values)}"
      } == {
      "aws:SourceAccount" = "StringEquals 123456789012"
      "aws:SourceArn"     = "StringEquals arn:aws:scheduler:us-east-1:123456789012:schedule-group/default"
    }
    error_message = "The role must be tied to the schedules of this account: AWS takes the ARN of the schedule group there, never the one of the schedule."
  }
}
