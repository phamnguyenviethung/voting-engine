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
