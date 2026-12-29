# What the module puts in a distribution, with and without the API. The blocks of a distribution are out of reach of a
# test of the whole stack, so these runs plan the module alone.
mock_provider "aws" {
  mock_data "aws_iam_policy_document" {
    defaults = {
      json = "{}"
    }
  }
}

variables {
  name                       = "app"
  domain_name                = "example.dev"
  bucket_name                = "vortex-site-app-123456789012-us-east-1-an"
  zone_id                    = "Z0123456789EXAMPLE"
  certificate_arn            = "arn:aws:acm:us-east-1:123456789012:certificate/00000000-0000-0000-0000-000000000000"
  cache_policy_id            = "caching-optimized"
  response_headers_policy_id = "security-headers"
  function_arn               = "arn:aws:cloudfront::123456789012:function/spa-rewrite"
}

run "only_the_bucket_by_default" {
  command = plan

  module {
    source = "./modules/spa"
  }

  assert {
    condition     = toset(nonsensitive(aws_cloudfront_distribution.site.origin)[*].origin_id) == toset(["s3-app"])
    error_message = "Without an API the bucket must be the only origin."
  }

  # checkov does not read who a bucket policy lets in. A statement without an effect allows
  assert {
    condition = toset(flatten([
      for statement in data.aws_iam_policy_document.site.statement : [for who in statement.principals : who.identifiers]
      if statement.effect != "Deny"
    ])) == toset(["cloudfront.amazonaws.com"])
    error_message = "Only CloudFront may read the bucket."
  }

  assert {
    condition     = length(aws_cloudfront_distribution.site.ordered_cache_behavior) == 0
    error_message = "Without an API every path must take the default behavior."
  }

  assert {
    condition     = one(aws_cloudfront_distribution.site.default_cache_behavior).allowed_methods == toset(["GET", "HEAD"])
    error_message = "The bucket is read only."
  }
}

run "the_api_behavior" {
  command = plan

  module {
    source = "./modules/spa"
  }

  variables {
    api = {
      domain_name           = "origin.example.dev"
      cache_policy          = { id = "caching-disabled" }
      origin_request_policy = { id = "all-viewer-except-host-header" }
    }
    origin_verify_secret = "test-only-test-only-test-only-32"
  }

  assert {
    condition     = one(aws_cloudfront_distribution.site.ordered_cache_behavior).path_pattern == "/api/*"
    error_message = "Only /api/* may leave the bucket."
  }

  assert {
    condition     = one(aws_cloudfront_distribution.site.ordered_cache_behavior).allowed_methods == toset(["DELETE", "GET", "HEAD", "OPTIONS", "PATCH", "POST", "PUT"])
    error_message = "The API needs every method: signing in is a POST."
  }

  assert {
    condition = (
      one(aws_cloudfront_distribution.site.ordered_cache_behavior).cache_policy_id == "caching-disabled" &&
      one(aws_cloudfront_distribution.site.ordered_cache_behavior).origin_request_policy_id == "all-viewer-except-host-header" &&
      one(aws_cloudfront_distribution.site.ordered_cache_behavior).response_headers_policy_id == "security-headers"
    )
    error_message = "The behavior must take the two policies of the API and the security headers of the site."
  }

  assert {
    condition     = one(aws_cloudfront_distribution.site.ordered_cache_behavior).viewer_protocol_policy == "https-only"
    error_message = "Plain HTTP must be refused: a redirect would answer after the password already crossed in clear."
  }

  assert {
    condition = (
      length(one(aws_cloudfront_distribution.site.ordered_cache_behavior).function_association) == 0 &&
      length(aws_cloudfront_distribution.site.custom_error_response) == 0
    )
    error_message = "A 403 or 404 of the API must reach the app as it came, never as index.html."
  }

  assert {
    condition = [
      for origin in nonsensitive(aws_cloudfront_distribution.site.origin) :
      "${origin.domain_name} ${join(",", [for config in origin.custom_origin_config : "${config.origin_protocol_policy} ${config.https_port} ${config.ip_address_type} ${join(",", config.origin_ssl_protocols)}"])}"
      if origin.origin_id == one(aws_cloudfront_distribution.site.ordered_cache_behavior).target_origin_id
    ] == ["origin.example.dev https-only 443 ipv6 TLSv1.2"]
    error_message = "CloudFront must reach the instance over IPv6 and TLS only. Without a certificate there the answer is a 502, and nothing crosses in clear."
  }

  assert {
    condition = flatten([
      for origin in nonsensitive(aws_cloudfront_distribution.site.origin) :
      [for header in origin.custom_header : "${origin.origin_id} ${header.name}=${header.value}"]
    ]) == ["api-app X-Origin-Verify=test-only-test-only-test-only-32"]
    error_message = "The secret must go to the API's origin, in X-Origin-Verify, and to no other."
  }

  assert {
    condition     = one(aws_cloudfront_distribution.site.default_cache_behavior).target_origin_id == "s3-app"
    error_message = "Every other path must keep coming from the bucket."
  }
}
