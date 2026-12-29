output "instance_id" {
  description = "Id of the demo instance, or null while demo_enabled is false."
  value       = one(aws_instance.demo[*].id)
}

output "public_ipv4" {
  description = "Public IPv4 address of the demo instance, or null while demo_enabled is false. It changes on every launch."
  value       = one(aws_instance.demo[*].public_ip)
}

output "data_volume_id" {
  description = "Id of the data volume, which survives the instance."
  value       = aws_ebs_volume.data.id
}

output "data_snapshot_policy_id" {
  description = "Id of the Data Lifecycle Manager policy that snapshots the data volume, to check its state."
  value       = aws_dlm_lifecycle_policy.data.id
}

output "security_group_id" {
  description = "Id of the demo-origin security group (IPv4 ingress and all egress)."
  value       = aws_security_group.origin.id
}

output "security_group_ipv6_id" {
  description = "Id of the demo-origin-ipv6 security group (IPv6 ingress only)."
  value       = aws_security_group.origin_ipv6.id
}

output "availability_zone" {
  description = "Name of the availability zone the subnet and the data volume live in."
  value       = aws_subnet.public.availability_zone
}

output "sns_topico_eventos_arn" {
  description = "ARN of the events topic, for VORTEX_SNS_TOPICO_EVENTOS of the application service."
  value       = aws_sns_topic.eventos.arn
}

output "alerting_fila_url" {
  description = "URL of the alerting service's movements queue (ALERTING_SQS_FILA takes its name)."
  value       = aws_sqs_queue.alerting.url
}

output "alerting_dlq_url" {
  description = "URL of the alerting queue's dead letter queue, where invalid messages end up."
  value       = aws_sqs_queue.alerting_dlq.url
}
