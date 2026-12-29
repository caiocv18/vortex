# The public zone belongs to the foundation stack; this stack only adds a record to it. Read
# only while there is an instance.
data "aws_route53_zone" "primary" {
  count = var.demo_enabled ? 1 : 0

  name         = var.domain_name
  private_zone = false
}

# The name by which CloudFront finds the instance (the /api route of the site stack). IPv6
# only: that address stays with the instance when it stops and starts, and the public IPv4 one
# does not. A new instance gets a new address, hence the short TTL. Publishing it opens
# nothing: the security groups let in CloudFront alone.
resource "aws_route53_record" "origin" {
  count = var.demo_enabled ? 1 : 0

  zone_id = data.aws_route53_zone.primary[0].zone_id
  name    = "origin.${var.domain_name}"
  type    = "AAAA"
  ttl     = 60
  records = aws_instance.demo[0].ipv6_addresses
}
