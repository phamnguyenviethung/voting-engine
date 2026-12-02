variable "name" {
  description = "Name prefix of the roles."
  type        = string
}

variable "workloads" {
  description = "Workload name to the ECR repositories and secrets it needs, plus the AWS API calls of its task role."
  type = map(object({
    repository_arns = list(string)
    secret_arns     = list(string)
    task_statements = optional(list(object({
      actions   = list(string)
      resources = list(string)
    })), [])
  }))
}

variable "secrets_kms_key_arn" {
  description = "Key that encrypts the secrets the execution roles read."
  type        = string
}

variable "log_group_prefix" {
  description = "Prefix of the CloudWatch log groups the workloads write to (no leading or trailing slash)."
  type        = string
}
