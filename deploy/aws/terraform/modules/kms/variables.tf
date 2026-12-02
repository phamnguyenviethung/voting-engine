variable "name" {
  description = "Name prefix; keys are aliased alias/<name>-<purpose>."
  type        = string
}

variable "keys" {
  description = "Purpose to description."
  type        = map(string)
}

variable "deletion_window_days" {
  description = "Waiting period before a deleted key is destroyed (7-30)."
  type        = number
  default     = 7
}
