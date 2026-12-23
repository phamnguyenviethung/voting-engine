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
    "payment-service"  = ["internal-token", "db-payment-service", "fake-provider-secret", "sepay-merchant-id", "sepay-secret-key", "sepay-ipn-secret-key"]
  }

  # PostgreSQL role of each database credential secret (the roles are created from deploy/postgres/init)
  database_role_secrets = {
    "db-voting-service"   = "voting_service"
    "db-voting-worker"    = "voting_worker"
    "db-campaign-service" = "campaign_service"
    "db-credit-service"   = "credit_service"
    "db-identity-service" = "identity_service"
    "db-payment-service"  = "payment_service"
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
  logs_kms_key_arn   = module.kms.key_arns["logs"]
}

module "kms" {
  source = "./modules/kms"

  name = local.name
  keys = {
    data     = { description = "Encrypts data at rest: container images, databases, Kafka, Redis" }
    secrets  = { description = "Encrypts Secrets Manager secrets" }
    identity = { description = "Protects identity-service data: PII and token signing keys" }
    logs     = { description = "Encrypts CloudWatch log groups", cloudwatch_logs = true }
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

  generated_secrets = ["internal-token", "signals-key", "pow-secret", "fake-provider-secret"]

  database_credentials = local.database_role_secrets

  external_secrets = ["google-client-secret", "sepay-merchant-id", "sepay-secret-key", "sepay-ipn-secret-key"]
}

module "eks" {
  source           = "./modules/eks"
  logs_kms_key_arn = module.kms.key_arns["logs"]

  name                       = local.name
  kubernetes_version         = var.kubernetes_version
  subnet_ids                 = module.network.private_subnet_ids
  kms_key_arn                = module.kms.key_arns["data"]
  endpoint_public_access     = var.eks_endpoint_public_access
  public_access_cidrs        = var.eks_public_access_cidrs
  managed_node_group_enabled = var.eks_managed_node_group_enabled
  addons_enabled             = var.eks_addons_enabled
  node_instance_types        = var.eks_node_instance_types
  node_desired_size          = var.eks_node_desired_size
  node_min_size              = var.eks_node_min_size
  node_max_size              = var.eks_node_max_size
}

locals {
  # Secrets that do not live in the secrets module: the SMTP login of identity-service and the MSK login of every Kafka client
  extra_secret_arns = {
    "identity-service" = [module.mail.smtp_secret_arn]
    "campaign-service" = compact([module.kafka.scram_secret_arn])
    "credit-service"   = compact([module.kafka.scram_secret_arn])
    "payment-service"  = compact([module.kafka.scram_secret_arn])
    "voting-worker"    = compact([module.kafka.scram_secret_arn])
  }

  # Secrets each workload's IAM role may read
  iam_workloads = merge(
    {
      for workload, secret_keys in local.workload_secrets : workload => {
        secret_arns = concat(
          [for key in secret_keys : module.secrets.secret_arns[key]],
          lookup(local.extra_secret_arns, workload, []),
        )
      }
    },
    {
      # One-off job that creates the roles and schemas of every database: it reads each instance's generated master
      # credentials and the password of every database role.
      "db-bootstrap" = {
        secret_arns = concat(
          [for db in module.postgres : db.master_secret_arn],
          [for key in keys(local.database_role_secrets) : module.secrets.secret_arns[key]],
        )
      }
    },
  )
}

module "iam" {
  source = "./modules/iam"

  name                = local.name
  namespace           = var.kubernetes_namespace
  oidc_provider_arn   = module.eks.oidc_provider_arn
  oidc_issuer         = module.eks.oidc_issuer
  secrets_kms_key_arn = module.kms.key_arns["secrets"]

  workloads = local.iam_workloads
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

  name                         = local.name
  context                      = each.key
  vpc_id                       = module.network.vpc_id
  subnet_group_name            = module.network.db_subnet_group_name
  allowed_security_groups      = { eks-cluster = module.eks.cluster_security_group_id }
  kms_key_arn                  = module.kms.key_arns[each.value.kms_key]
  master_secret_kms_key_arn    = module.kms.key_arns["secrets"]
  instance_class               = each.value.instance_class
  multi_az                     = var.database_multi_az
  backup_retention_days        = var.database_backup_retention_days
  deletion_protection          = var.database_deletion_protection
  skip_final_snapshot          = !var.database_deletion_protection
  force_ssl                    = var.database_force_ssl
  performance_insights_enabled = var.database_performance_insights
  monitoring_interval          = var.database_monitoring_interval
}

module "redis" {
  source = "./modules/redis"

  name                       = local.name
  vpc_id                     = module.network.vpc_id
  subnet_group_name          = module.network.elasticache_subnet_group_name
  allowed_security_groups    = { eks-cluster = module.eks.cluster_security_group_id }
  kms_key_arn                = module.kms.key_arns["data"]
  node_type                  = var.redis_node_type
  node_count                 = var.redis_node_count
  transit_encryption_enabled = var.redis_transit_encryption
}

module "kafka" {
  source                      = "./modules/kafka"
  authentication              = var.kafka_authentication
  secrets_kms_key_arn         = module.kms.key_arns["secrets"]
  secret_recovery_window_days = var.secret_recovery_window_days
  logs_kms_key_arn            = module.kms.key_arns["logs"]

  name                     = local.name
  vpc_id                   = module.network.vpc_id
  subnet_ids               = module.network.data_subnet_ids
  allowed_security_groups  = { eks-cluster = module.eks.cluster_security_group_id }
  kms_key_arn              = module.kms.key_arns["data"]
  kafka_version            = var.kafka_version
  instance_type            = var.kafka_instance_type
  volume_size              = var.kafka_volume_size
  client_broker_encryption = var.kafka_client_broker_encryption
}

module "edge" {
  source = "./modules/edge"

  providers = {
    aws        = aws
    aws.global = aws.global
  }

  name                     = local.name
  vpc_id                   = module.network.vpc_id
  public_subnet_ids        = module.network.public_subnet_ids
  certificate_arn          = var.certificate_arn
  vpc_cidr                 = var.vpc_cidr
  allow_plain_http         = var.edge_allow_plain_http
  restrict_to_cloudfront   = var.edge_restrict_to_cloudfront
  logs_force_destroy       = !var.edge_deletion_protection
  rate_limit_per_5_minutes = var.edge_rate_limit_per_5_minutes
  deletion_protection      = var.edge_deletion_protection
}

module "mail" {
  source = "./modules/mail"

  name                        = local.name
  domain                      = var.mail_domain
  secrets_kms_key_arn         = module.kms.key_arns["secrets"]
  secret_recovery_window_days = var.secret_recovery_window_days
}

module "observability" {
  source = "./modules/observability"

  providers = {
    aws        = aws
    aws.global = aws.global
  }

  name                       = local.name
  alarm_email                = var.alarm_email
  databases                  = { for context, db in module.postgres : context => db.identifier }
  redis_replication_group_id = module.redis.replication_group_id
  kafka_cluster_name         = module.kafka.cluster_name
  kafka_broker_count         = module.kafka.broker_count
  alb_arn_suffix             = module.edge.alb_arn_suffix
  target_group_arn_suffix    = module.edge.target_group_arn_suffix
  cloudfront_distribution_id = module.edge.distribution_id
  web_acl_name               = module.edge.web_acl_name
}
