variable "name" {
  type = string
}

variable "domain" {
  description = "Domain mail is sent from; it must be verified with the DKIM records this module outputs."
  type        = string
}

variable "secrets_kms_key_arn" {
  description = "Key that encrypts the SMTP credentials secret."
  type        = string
}

variable "secret_recovery_window_days" {
  type = number
}
