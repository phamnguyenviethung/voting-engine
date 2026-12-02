variable "name" {
  description = "Name prefix; keys are aliased alias/<name>-<purpose>."
  type        = string
}

variable "keys" {
  description = "Purpose to key settings; cloudwatch_logs lets the CloudWatch Logs service use the key."
  type = map(object({
    description     = string
    cloudwatch_logs = optional(bool, false)
  }))
}

variable "deletion_window_days" {
  description = "Waiting period before a deleted key is destroyed (7-30)."
  type        = number
  default     = 7
}
