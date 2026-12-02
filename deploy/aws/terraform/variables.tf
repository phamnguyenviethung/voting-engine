variable "region" {
  description = "AWS region. `lstk terraform` pins LocalStack to us-east-1 regardless of this value."
  type        = string
  default     = "ap-southeast-1"
}

variable "environment" {
  description = "Environment name; part of every resource name (votee-<environment>-...)."
  type        = string
  default     = "local"
}

variable "vpc_cidr" {
  description = "CIDR block of the VPC."
  type        = string
  default     = "10.0.0.0/16"
}

variable "az_count" {
  description = "Number of Availability Zones used by every subnet tier."
  type        = number
  default     = 2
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

variable "kafka_client_broker_encryption" {
  description = "TLS, TLS_PLAINTEXT or PLAINTEXT between clients and brokers. The services do not configure TLS for Kafka yet."
  type        = string
  default     = "TLS"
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
