variable "name" {
  type = string
}

variable "vpc_id" {
  type = string
}

variable "public_subnet_ids" {
  description = "Subnets of the internet-facing load balancer."
  type        = list(string)
}

variable "target_port" {
  description = "Port the gateway (Envoy) listens on."
  type        = number
  default     = 8000
}

variable "health_check_path" {
  type    = string
  default = "/healthz"
}

variable "certificate_arn" {
  description = "ACM certificate of the load balancer. Empty serves plain HTTP, which only suits an environment without a domain."
  type        = string
  default     = ""
}

variable "rate_limit_per_5_minutes" {
  description = "Requests per client IP in five minutes before the web ACL blocks it. Complements the per-route buckets of the gateway."
  type        = number
}

variable "deletion_protection" {
  type = bool
}
