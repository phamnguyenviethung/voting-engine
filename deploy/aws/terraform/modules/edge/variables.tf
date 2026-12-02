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

variable "vpc_cidr" {
  description = "VPC CIDR: the only place the load balancer sends traffic to."
  type        = string
}

variable "allow_plain_http" {
  description = "Serve the origin over plain HTTP when no certificate is given. Only for an environment that never sees real traffic."
  type        = bool
  default     = false
}

variable "restrict_to_cloudfront" {
  description = "Accept connections only from CloudFront's origin-facing address list (the managed prefix list). LocalStack has no such list."
  type        = bool
  default     = true
}

variable "log_retention_days" {
  description = "Days CloudFront and load balancer access logs are kept."
  type        = number
  default     = 90
}

variable "logs_force_destroy" {
  description = "Delete the log bucket even when it holds logs."
  type        = bool
  default     = false
}
