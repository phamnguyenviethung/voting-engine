variable "name" {
  description = "Name prefix of the roles."
  type        = string
}

variable "namespace" {
  description = "Kubernetes namespace of the workloads."
  type        = string
}

variable "oidc_provider_arn" {
  description = "IAM OIDC provider of the EKS cluster."
  type        = string
}

variable "oidc_issuer" {
  description = "Issuer of that provider without the scheme."
  type        = string
}

variable "workloads" {
  description = "Workload name to the secrets it reads and the extra AWS API calls its role allows. The workload name is also the service account name."
  type = map(object({
    secret_arns = list(string)
    statements = optional(list(object({
      actions   = list(string)
      resources = list(string)
    })), [])
  }))
}

variable "secrets_kms_key_arn" {
  description = "Key that encrypts the secrets the roles read."
  type        = string
}
