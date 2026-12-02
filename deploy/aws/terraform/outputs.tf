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

output "execution_role_arns" {
  value = module.iam.execution_role_arns
}

output "task_role_arns" {
  value = module.iam.task_role_arns
}
