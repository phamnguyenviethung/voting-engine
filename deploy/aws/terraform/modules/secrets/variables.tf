variable "name" {
  description = "Name prefix; secrets are named <name>/<key>."
  type        = string
}

variable "kms_key_arn" {
  description = "Key that encrypts every secret."
  type        = string
}

variable "recovery_window_days" {
  description = "Secrets Manager recovery window; 0 deletes immediately."
  type        = number
}

variable "generated_secrets" {
  description = "Keys of random secrets created and owned by Terraform."
  type        = set(string)
}

variable "database_credentials" {
  description = "Secret key to PostgreSQL role name; stored as {username, password} JSON with a generated password."
  type        = map(string)
}

variable "external_secrets" {
  description = "Keys of secrets issued by a third party (Google, SePay). Terraform creates the container with a placeholder; the real value is set out-of-band and never enters Terraform state."
  type        = set(string)
}
