variable "name" {
  description = "Name prefix of the instance (<name>-<context>)."
  type        = string
}

variable "context" {
  description = "Bounded context the instance belongs to (voting, campaign, ...)."
  type        = string
}

variable "vpc_id" {
  type = string
}

variable "subnet_group_name" {
  description = "DB subnet group in the data tier."
  type        = string
}

variable "allowed_security_groups" {
  description = "Source name to security group ID allowed to connect. The names are static so the rules can be planned before the groups exist."
  type        = map(string)
}

variable "kms_key_arn" {
  description = "Key that encrypts the storage."
  type        = string
}

variable "master_secret_kms_key_arn" {
  description = "Key that encrypts the master credentials secret RDS creates."
  type        = string
}

variable "engine_version" {
  type    = string
  default = "17.5"
}

variable "instance_class" {
  type = string
}

variable "allocated_storage" {
  description = "Initial storage in GiB."
  type        = number
  default     = 20
}

variable "max_allocated_storage" {
  description = "Storage autoscaling ceiling in GiB."
  type        = number
  default     = 100
}

variable "multi_az" {
  type = bool
}

variable "backup_retention_days" {
  type = number
}

variable "deletion_protection" {
  type = bool
}

variable "skip_final_snapshot" {
  type = bool
}

variable "force_ssl" {
  description = "Reject connections that do not use TLS."
  type        = bool
}

variable "performance_insights_enabled" {
  type = bool
}

variable "monitoring_interval" {
  description = "Seconds between enhanced monitoring samples; 0 turns it off."
  type        = number
}
