variable "name" {
  type = string
}

variable "vpc_id" {
  type = string
}

variable "subnet_ids" {
  description = "Data-tier subnets, one broker per subnet."
  type        = list(string)
}

variable "allowed_security_groups" {
  description = "Source name to security group ID allowed to connect. The names are static so the rules can be planned before the groups exist."
  type        = map(string)
}

variable "kms_key_arn" {
  description = "Key that encrypts data at rest."
  type        = string
}

variable "kafka_version" {
  type = string
}

variable "instance_type" {
  type = string
}

variable "volume_size" {
  description = "EBS volume per broker in GiB."
  type        = number
}

variable "client_broker_encryption" {
  description = "TLS, TLS_PLAINTEXT or PLAINTEXT between clients and brokers."
  type        = string
}

variable "log_retention_days" {
  type    = number
  default = 30
}

variable "logs_kms_key_arn" {
  description = "Key that encrypts the CloudWatch log groups."
  type        = string
}

variable "authentication" {
  description = "scram: clients log in with SASL/SCRAM-SHA-512 (needs TLS). unauthenticated: access is limited by the security group only."
  type        = string

  validation {
    condition     = contains(["scram", "unauthenticated"], var.authentication)
    error_message = "Use scram or unauthenticated."
  }
}

variable "secrets_kms_key_arn" {
  description = "Customer-managed key of the SCRAM secret (MSK refuses secrets encrypted with the default key)."
  type        = string
}

variable "secret_recovery_window_days" {
  type = number
}
