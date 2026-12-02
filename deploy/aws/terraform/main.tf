locals {
  name = "votee-${var.environment}"

  # Workloads and what each one reads. Mirrors deploy/docker-compose.stack.yml: every service receives the internal
  # token, each database role is used by exactly one workload, and third-party credentials reach only their consumer.
  workload_secrets = {
    "voting-api"       = ["internal-token", "signals-key", "pow-secret", "db-voting-service"]
    "voting-worker"    = ["internal-token", "signals-key", "db-voting-worker"]
    "voting-migrate"   = ["db-voting-service"]
    "campaign-service" = ["internal-token", "db-campaign-service"]
    "credit-service"   = ["internal-token", "db-credit-service"]
    "identity-service" = ["internal-token", "db-identity-service", "google-client-secret"]
    "payment-service"  = ["internal-token", "db-payment-service", "sepay-merchant-id", "sepay-secret-key", "sepay-ipn-secret-key"]
  }

  # One image repository per workload
  images = toset(keys(local.workload_secrets))
}

module "network" {
  source = "./modules/network"

  name               = local.name
  cidr               = var.vpc_cidr
  az_count           = var.az_count
  single_nat_gateway = var.single_nat_gateway
}

module "kms" {
  source = "./modules/kms"

  name = local.name
  keys = {
    data     = "Encrypts data at rest: container images, databases, Kafka, Redis"
    secrets  = "Encrypts Secrets Manager secrets"
    identity = "Protects identity-service data: PII and token signing keys"
  }
}

module "registry" {
  source = "./modules/registry"

  name         = local.name
  images       = local.images
  kms_key_arn  = module.kms.key_arns["data"]
  force_delete = var.ecr_force_delete
}

module "secrets" {
  source = "./modules/secrets"

  name                 = local.name
  kms_key_arn          = module.kms.key_arns["secrets"]
  recovery_window_days = var.secret_recovery_window_days

  generated_secrets = ["internal-token", "signals-key", "pow-secret"]

  database_credentials = {
    "db-voting-service"   = "voting_service"
    "db-voting-worker"    = "voting_worker"
    "db-campaign-service" = "campaign_service"
    "db-credit-service"   = "credit_service"
    "db-identity-service" = "identity_service"
    "db-payment-service"  = "payment_service"
  }

  external_secrets = ["google-client-secret", "sepay-merchant-id", "sepay-secret-key", "sepay-ipn-secret-key"]
}

module "iam" {
  source = "./modules/iam"

  name                = local.name
  secrets_kms_key_arn = module.kms.key_arns["secrets"]
  log_group_prefix    = local.name

  workloads = {
    for workload, secret_keys in local.workload_secrets : workload => {
      repository_arns = [module.registry.repository_arns[workload]]
      secret_arns     = [for key in secret_keys : module.secrets.secret_arns[key]]
    }
  }
}

locals {
  # One PostgreSQL instance per bounded context. identity holds PII and uses its own key.
  databases = {
    voting   = { instance_class = var.voting_database_instance_class, kms_key = "data" }
    campaign = { instance_class = var.database_instance_class, kms_key = "data" }
    credit   = { instance_class = var.database_instance_class, kms_key = "data" }
    identity = { instance_class = var.database_instance_class, kms_key = "identity" }
    payment  = { instance_class = var.database_instance_class, kms_key = "data" }
  }
}

module "postgres" {
  source   = "./modules/postgres"
  for_each = local.databases

  name                      = local.name
  context                   = each.key
  vpc_id                    = module.network.vpc_id
  subnet_group_name         = module.network.db_subnet_group_name
  allowed_security_groups   = { workloads = module.network.workloads_security_group_id }
  kms_key_arn               = module.kms.key_arns[each.value.kms_key]
  master_secret_kms_key_arn = module.kms.key_arns["secrets"]
  instance_class            = each.value.instance_class
  multi_az                  = var.database_multi_az
  backup_retention_days     = var.database_backup_retention_days
  deletion_protection       = var.database_deletion_protection
  skip_final_snapshot       = !var.database_deletion_protection
  force_ssl                 = var.database_force_ssl
}

module "redis" {
  source = "./modules/redis"

  name                       = local.name
  vpc_id                     = module.network.vpc_id
  subnet_group_name          = module.network.elasticache_subnet_group_name
  allowed_security_groups    = { workloads = module.network.workloads_security_group_id }
  kms_key_arn                = module.kms.key_arns["data"]
  node_type                  = var.redis_node_type
  node_count                 = var.redis_node_count
  transit_encryption_enabled = var.redis_transit_encryption
}

module "kafka" {
  source = "./modules/kafka"

  name                     = local.name
  vpc_id                   = module.network.vpc_id
  subnet_ids               = module.network.data_subnet_ids
  allowed_security_groups  = { workloads = module.network.workloads_security_group_id }
  kms_key_arn              = module.kms.key_arns["data"]
  kafka_version            = var.kafka_version
  instance_type            = var.kafka_instance_type
  volume_size              = var.kafka_volume_size
  client_broker_encryption = var.kafka_client_broker_encryption
}
