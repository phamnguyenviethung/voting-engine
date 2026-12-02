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
