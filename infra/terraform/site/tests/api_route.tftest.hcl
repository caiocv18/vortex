# Plans the stack against a mocked provider: no credentials, no AWS account and nothing created.
mock_provider "aws" {
  mock_data "aws_iam_policy_document" {
    defaults = {
      json = "{}"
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

  # Read while planning: the names are the keys of the validation records, and the ARN has to look like one
  override_resource {
    target          = aws_acm_certificate.site
    override_during = plan
    values = {
      arn = "arn:aws:acm:us-east-1:123456789012:certificate/00000000-0000-0000-0000-000000000000"
      domain_validation_options = [
        {
          domain_name           = "caiocv.dev"
          resource_record_name  = "_validation.caiocv.dev."
          resource_record_type  = "CNAME"
          resource_record_value = "_validation.example.com."
        },
      ]
    }
  }
}

run "off_by_default" {
  command = plan

  assert {
    condition     = module.spa["app"].path_origins == {} && module.spa["login"].path_origins == {}
    error_message = "With api_enabled off, no path may leave the bucket."
  }

  assert {
    condition = (
      length(data.aws_cloudfront_cache_policy.caching_disabled) == 0 &&
      length(data.aws_cloudfront_origin_request_policy.all_viewer_except_host_header) == 0
    )
    error_message = "With api_enabled off, the policies of the route must not even be read."
  }

  assert {
    condition = (
      length(one(aws_cloudfront_response_headers_policy.site.security_headers_config).content_security_policy) == 0 &&
      toset(one(aws_cloudfront_response_headers_policy.site.custom_headers_config).items[*].header) == toset(["Content-Security-Policy-Report-Only", "Permissions-Policy"])
    )
    error_message = "With api_enabled off, the content security policy must only report."
  }
}

run "the_route_on_both_hosts" {
  command = plan

  variables {
    api_enabled          = true
    origin_verify_secret = "test-only-test-only-test-only-32"
  }

  assert {
    condition = (
      module.spa["app"].path_origins == { "/api/*" = "api-app" } &&
      module.spa["login"].path_origins == { "/api/*" = "api-login" }
    )
    error_message = "Each app calls the API on its own host, so both distributions need the route."
  }

  assert {
    condition = (
      local.api.cache_policy.name == "Managed-CachingDisabled" &&
      local.api.origin_request_policy.name == "Managed-AllViewerExceptHostHeader"
    )
    error_message = "The route must cache nothing, and forward everything but the Host header, which has to match the origin's certificate."
  }

  assert {
    condition     = local.api.domain_name == "origin.caiocv.dev"
    error_message = "The origin must be the name that the demo stack publishes."
  }

  assert {
    condition = (
      one(one(aws_cloudfront_response_headers_policy.site.security_headers_config).content_security_policy).content_security_policy == local.content_security_policy &&
      one(one(aws_cloudfront_response_headers_policy.site.security_headers_config).content_security_policy).override &&
      toset(one(aws_cloudfront_response_headers_policy.site.custom_headers_config).items[*].header) == toset(["Permissions-Policy"])
    )
    error_message = "With the API online, the content security policy must be enforced and no longer only reported."
  }
}

run "refused_without_the_secret" {
  command = plan

  variables {
    api_enabled = true
  }

  expect_failures = [var.origin_verify_secret]
}

run "refused_with_an_empty_secret" {
  command = plan

  variables {
    api_enabled          = true
    origin_verify_secret = ""
  }

  expect_failures = [var.origin_verify_secret]
}

run "refused_with_a_short_secret" {
  command = plan

  variables {
    api_enabled          = true
    origin_verify_secret = "test-only-test-only-test-only-3"
  }

  expect_failures = [var.origin_verify_secret]
}

run "refused_with_a_secret_the_gateway_could_not_hold" {
  command = plan

  variables {
    api_enabled          = true
    origin_verify_secret = "test-only-test-only-test-only-32\" quoted"
  }

  expect_failures = [var.origin_verify_secret]
}
