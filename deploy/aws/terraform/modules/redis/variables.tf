variable "name" {
  type = string
}

variable "vpc_id" {
  type = string
}

variable "subnet_group_name" {
  type = string
}

variable "allowed_security_groups" {
  description = "Source name to security group ID allowed to connect. The names are static so the rules can be planned before the groups exist."
  type        = map(string)
}

variable "kms_key_arn" {
  description = "Key that encrypts data at rest."
  type        = string
}

variable "node_type" {
  type = string
}

variable "node_count" {
  description = "Nodes in the replication group; more than one enables a replica and automatic failover."
  type        = number
}

variable "transit_encryption_enabled" {
  description = "Require TLS between clients and nodes."
  type        = bool
}
