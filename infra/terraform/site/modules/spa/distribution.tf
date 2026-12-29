resource "aws_cloudfront_origin_access_control" "site" {
  name                              = "vortex-site-${var.name}"
  description                       = "Signed requests from the ${var.domain_name} distribution to its bucket"
  origin_access_control_origin_type = "s3"
  signing_behavior                  = "always"
  signing_protocol                  = "sigv4"
}

locals {
  origin_id     = "s3-${var.name}"
  api_origin_id = "api-${var.name}"
}

resource "aws_cloudfront_distribution" "site" { # NOSONAR(terraform:S6258) standard logs need a log bucket and nobody would read them; accepted risk
  #checkov:skip=CKV_AWS_68:AWS WAF costs at least US$ 5/month per web ACL, half the budget; the API behind /api/* checks every token and limits failed logins itself
  #checkov:skip=CKV2_AWS_47:The Log4j rule needs AWS WAF; the images behind /api/* are scanned for vulnerable jars (ADR 0004)
  #checkov:skip=CKV_AWS_86:Standard logs need a log bucket and nobody would read them
  #checkov:skip=CKV_AWS_310:One S3 origin in one region; a failover origin would need a second bucket kept in sync
  #checkov:skip=CKV_AWS_374:The portfolio is public on purpose; no country is blocked
  enabled             = true
  comment             = "Vortex ${var.name} single-page app at ${var.domain_name} (infra/terraform/site)"
  aliases             = [var.domain_name]
  default_root_object = "index.html"
  is_ipv6_enabled     = true
  http_version        = "http2and3"
  # Every edge, the South America ones included: within the always free tier the price
  # class changes nothing, and the audience is in Brazil.
  price_class = "PriceClass_All"

  # No s3_origin_config: with an origin access control, CloudFront signs the requests
  # itself and the legacy origin access identity stays empty.
  origin {
    origin_id                = local.origin_id
    domain_name              = aws_s3_bucket.site.bucket_regional_domain_name
    origin_access_control_id = aws_cloudfront_origin_access_control.site.id
  }

  # The demo instance, over IPv6 only: its public IPv4 address changes on every start.
  # https-only is the lock of this route, and no variable changes it. While the origin has no
  # certificate CloudFront answers 502, and neither a password nor the secret below leaves the
  # edge in clear.
  dynamic "origin" {
    for_each = var.api[*]

    content {
      origin_id   = local.api_origin_id
      domain_name = origin.value.domain_name

      # A stopped instance does not answer at all, and the default is 3 attempts of 10 seconds
      connection_attempts = 2
      connection_timeout  = 5

      custom_origin_config {
        http_port              = 80 # required by the provider and never used
        https_port             = 443
        origin_protocol_policy = "https-only"
        origin_ssl_protocols   = ["TLSv1.2"]
        ip_address_type        = "ipv6"
      }

      # The security group lets every CloudFront distribution in, of any account. CloudFront
      # writes over whatever the viewer sent in this header.
      custom_header {
        name  = "X-Origin-Verify"
        value = var.origin_verify_secret
      }
    }
  }

  default_cache_behavior {
    target_origin_id           = local.origin_id
    viewer_protocol_policy     = "redirect-to-https"
    allowed_methods            = ["GET", "HEAD"]
    cached_methods             = ["GET", "HEAD"]
    compress                   = true
    cache_policy_id            = var.cache_policy_id
    response_headers_policy_id = var.response_headers_policy_id

    function_association {
      event_type   = "viewer-request"
      function_arn = var.function_arn
    }
  }

  # No function and no error page: a 403 or a 404 of the API reaches the app as it came.
  dynamic "ordered_cache_behavior" {
    for_each = var.api[*]

    content {
      path_pattern     = "/api/*"
      target_origin_id = local.api_origin_id
      # Not redirect-to-https: a POST to http:// would have sent its password in clear before
      # the redirect came back
      viewer_protocol_policy     = "https-only"
      allowed_methods            = ["DELETE", "GET", "HEAD", "OPTIONS", "PATCH", "POST", "PUT"]
      cached_methods             = ["GET", "HEAD"] # required; the cache policy keeps nothing
      cache_policy_id            = ordered_cache_behavior.value.cache_policy.id
      origin_request_policy_id   = ordered_cache_behavior.value.origin_request_policy.id
      response_headers_policy_id = var.response_headers_policy_id
    }
  }

  restrictions {
    geo_restriction {
      restriction_type = "none"
    }
  }

  viewer_certificate {
    acm_certificate_arn      = var.certificate_arn
    ssl_support_method       = "sni-only"
    minimum_protocol_version = "TLSv1.2_2021"
  }
}
