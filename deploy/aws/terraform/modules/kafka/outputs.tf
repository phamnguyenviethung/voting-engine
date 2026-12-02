output "bootstrap_brokers" {
  description = "Bootstrap broker list matching the client_broker_encryption setting."
  value       = var.client_broker_encryption == "TLS" ? aws_msk_cluster.this.bootstrap_brokers_tls : aws_msk_cluster.this.bootstrap_brokers
}

output "security_group_id" {
  value = aws_security_group.this.id
}

output "cluster_name" {
  value = aws_msk_cluster.this.cluster_name
}

output "broker_count" {
  value = local.broker_count
}

output "scram_secret_arn" {
  description = "Secret holding {username, password} of the SCRAM login; null without SCRAM."
  value       = local.scram ? aws_secretsmanager_secret.scram[0].arn : null
}

output "scram_secret_name" {
  value = local.scram ? aws_secretsmanager_secret.scram[0].name : null
}
