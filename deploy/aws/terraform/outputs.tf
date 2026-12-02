output "vpc_id" {
  value = module.network.vpc_id
}

output "public_subnet_ids" {
  value = module.network.public_subnet_ids
}

output "private_subnet_ids" {
  value = module.network.private_subnet_ids
}

output "data_subnet_ids" {
  value = module.network.data_subnet_ids
}

output "kms_key_arns" {
  value = module.kms.key_arns
}

output "ecr_repository_urls" {
  value = module.registry.repository_urls
}

output "secret_arns" {
  value = module.secrets.secret_arns
}

output "eks_cluster_name" {
  value = module.eks.cluster_name
}

output "eks_cluster_endpoint" {
  value = module.eks.cluster_endpoint
}

output "workload_role_arns" {
  description = "Workload to IAM role ARN for the service account annotation."
  value       = module.iam.role_arns
}

output "postgres" {
  description = "Per bounded context: endpoint, port and the secret holding the generated master credentials."
  value = { for context, db in module.postgres : context => {
    address           = db.address
    port              = db.port
    master_secret_arn = db.master_secret_arn
  } }
}

output "redis_primary_endpoint" {
  value = module.redis.primary_endpoint
}

output "redis_port" {
  value = module.redis.port
}

output "kafka_bootstrap_brokers" {
  value = module.kafka.bootstrap_brokers
}

output "cloudfront_domain_name" {
  value = module.edge.cloudfront_domain_name
}

output "alb_dns_name" {
  value = module.edge.alb_dns_name
}

output "gateway_target_group_arn" {
  value = module.edge.target_group_arn
}

output "web_acl_arn" {
  value = module.edge.web_acl_arn
}

output "smtp_host" {
  value = module.mail.smtp_host
}

output "ses_dkim_tokens" {
  value = module.mail.dkim_tokens
}

output "alarm_topic_arn" {
  value = module.observability.alarm_topic_arn
}

output "dashboard_name" {
  value = module.observability.dashboard_name
}

output "workload_secret_arns" {
  description = "Workload to the ARNs of the secrets its IAM role is meant to read (checked by make aws-verify-iam)."
  value       = { for workload, config in local.iam_workloads : workload => config.secret_arns }
}
