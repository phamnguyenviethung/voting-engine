variable "region" {
  description = "AWS region. `lstk terraform` pins LocalStack to us-east-1 regardless of this value."
  type        = string
  default     = "ap-southeast-1"
}

variable "environment" {
  description = "Environment name; part of every resource name (votee-<environment>-...)."
  type        = string
  default     = "local"

  validation {
    condition     = can(regex("^[a-z][a-z0-9-]{1,14}$", var.environment))
    error_message = "The environment is part of every resource name: lowercase letters, digits and hyphens, 2-15 characters."
  }
}

variable "vpc_cidr" {
  description = "CIDR block of the VPC."
  type        = string
  default     = "10.0.0.0/16"

  validation {
    condition     = can(cidrhost(var.vpc_cidr, 0))
    error_message = "vpc_cidr must be a valid CIDR block."
  }
}

variable "az_count" {
  description = "Number of Availability Zones used by every subnet tier."
  type        = number
  default     = 2

  validation {
    condition     = var.az_count >= 2 && var.az_count <= 3
    error_message = "Use two or three Availability Zones."
  }
}

variable "single_nat_gateway" {
  description = "Share one NAT gateway across all AZs (cheaper, lower availability) instead of one per AZ."
  type        = bool
  default     = true
}

variable "secret_recovery_window_days" {
  description = "Secrets Manager recovery window; 0 deletes immediately so a local environment can be recreated."
  type        = number
  default     = 7

  validation {
    condition     = var.secret_recovery_window_days == 0 || (var.secret_recovery_window_days >= 7 && var.secret_recovery_window_days <= 30)
    error_message = "Secrets Manager accepts 0 (delete immediately) or 7-30 days."
  }
}

variable "ecr_force_delete" {
  description = "Delete ECR repositories even when they still contain images."
  type        = bool
  default     = false
}

variable "database_instance_class" {
  description = "Instance class of the campaign, credit, identity and payment PostgreSQL instances."
  type        = string
  default     = "db.t4g.small"
}

variable "voting_database_instance_class" {
  description = "Instance class of the voting PostgreSQL instance, which takes every vote."
  type        = string
  default     = "db.m7g.large"
}

variable "database_multi_az" {
  type    = bool
  default = true
}

variable "database_backup_retention_days" {
  type    = number
  default = 7
}

variable "database_deletion_protection" {
  type    = bool
  default = true
}

variable "database_force_ssl" {
  description = "Reject PostgreSQL connections that do not use TLS."
  type        = bool
  default     = true
}

variable "redis_node_type" {
  type    = string
  default = "cache.t4g.small"
}

variable "redis_node_count" {
  type    = number
  default = 2

  validation {
    condition     = var.redis_node_count >= 1 && var.redis_node_count <= 6
    error_message = "A replication group has one primary and up to five replicas."
  }
}

variable "redis_transit_encryption" {
  description = "Require TLS to Redis. The Go client does not configure TLS yet."
  type        = bool
  default     = true
}

variable "kafka_version" {
  type    = string
  default = "3.9.x"
}

variable "kafka_instance_type" {
  type    = string
  default = "kafka.m7g.large"
}

variable "kafka_volume_size" {
  type    = number
  default = 100
}

variable "kafka_authentication" {
  description = "scram: Kafka clients log in with SASL/SCRAM-SHA-512 over TLS. unauthenticated: only the security group limits access."
  type        = string
  default     = "scram"

  validation {
    condition     = contains(["scram", "unauthenticated"], var.kafka_authentication)
    error_message = "Use scram or unauthenticated."
  }
}

variable "kafka_client_broker_encryption" {
  description = "TLS, TLS_PLAINTEXT or PLAINTEXT between clients and brokers. The services do not configure TLS for Kafka yet."
  type        = string
  default     = "TLS"

  validation {
    condition     = contains(["TLS", "TLS_PLAINTEXT", "PLAINTEXT"], var.kafka_client_broker_encryption)
    error_message = "Use TLS, TLS_PLAINTEXT or PLAINTEXT."
  }
}

variable "kubernetes_namespace" {
  description = "Namespace the Votee workloads run in; part of the IRSA trust conditions."
  type        = string
  default     = "votee"
}

variable "kubernetes_version" {
  type    = string
  default = "1.33"
}

variable "eks_endpoint_public_access" {
  description = "Expose the Kubernetes API on a public endpoint."
  type        = bool
  default     = false
}

variable "eks_public_access_cidrs" {
  description = "Source ranges allowed on the public endpoint, when enabled."
  type        = list(string)
  default     = []
}

variable "eks_managed_node_group_enabled" {
  type    = bool
  default = true
}

variable "eks_node_instance_types" {
  type    = list(string)
  default = ["m7g.large"]
}

variable "eks_node_desired_size" {
  type    = number
  default = 3
}

variable "eks_node_min_size" {
  type    = number
  default = 3
}

variable "eks_node_max_size" {
  type    = number
  default = 10
}

variable "certificate_arn" {
  description = "ACM certificate for the load balancer (same region). Empty serves plain HTTP behind CloudFront."
  type        = string
  default     = ""
}

variable "edge_rate_limit_per_5_minutes" {
  type    = number
  default = 2000

  validation {
    condition     = var.edge_rate_limit_per_5_minutes >= 10
    error_message = "AWS WAF rate-based rules need a limit of at least 10."
  }
}

variable "edge_deletion_protection" {
  type    = bool
  default = true
}

variable "mail_domain" {
  description = "Domain identity-service sends mail from (SES identity). Must be a domain you control to leave the SES sandbox."
  type        = string
  default     = "votee.example"
}

variable "alarm_email" {
  description = "Address that receives alarm notifications. Empty creates the topic without a subscriber."
  type        = string
  default     = ""
}

variable "database_performance_insights" {
  type    = bool
  default = true
}

variable "database_monitoring_interval" {
  description = "Seconds between RDS enhanced monitoring samples; 0 turns it off."
  type        = number
  default     = 60
}

variable "edge_allow_plain_http" {
  description = "Serve the ALB origin over HTTP when no certificate is given."
  type        = bool
  default     = false
}

variable "edge_restrict_to_cloudfront" {
  description = "Accept connections to the ALB only from CloudFront's origin-facing prefix list."
  type        = bool
  default     = true
}

variable "eks_addons_enabled" {
  type    = bool
  default = true
}
