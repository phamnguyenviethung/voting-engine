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
