variable "name" {
  description = "Name prefix of the repositories (<name>/<image>)."
  type        = string
}

variable "images" {
  description = "Image names, one ECR repository each."
  type        = set(string)
}

variable "kms_key_arn" {
  description = "Key that encrypts the stored images."
  type        = string
}

variable "force_delete" {
  description = "Delete repositories that still contain images."
  type        = bool
  default     = false
}

variable "retained_images" {
  description = "Number of most recent tagged images kept per repository."
  type        = number
  default     = 20
}
