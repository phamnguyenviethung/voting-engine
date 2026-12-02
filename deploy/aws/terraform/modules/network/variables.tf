variable "name" {
  description = "Name prefix of every resource."
  type        = string
}

variable "cidr" {
  description = "CIDR block of the VPC."
  type        = string
}

variable "az_count" {
  description = "Number of Availability Zones per subnet tier."
  type        = number
}

variable "single_nat_gateway" {
  description = "Share one NAT gateway across all AZs instead of one per AZ."
  type        = bool
}
