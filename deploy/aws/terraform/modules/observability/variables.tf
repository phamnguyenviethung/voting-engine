variable "name" {
  type = string
}

variable "alarm_email" {
  description = "Address subscribed to the alarm topic; empty creates the topic without a subscriber."
  type        = string
  default     = ""
}

variable "databases" {
  description = "Bounded context to RDS instance identifier."
  type        = map(string)
}

variable "redis_replication_group_id" {
  type = string
}

variable "kafka_cluster_name" {
  type = string
}

variable "kafka_broker_count" {
  type = number
}

variable "alb_arn_suffix" {
  type = string
}

variable "target_group_arn_suffix" {
  type = string
}

variable "cloudfront_distribution_id" {
  type = string
}

variable "web_acl_name" {
  type = string
}

variable "thresholds" {
  description = "Alarm thresholds; percentages are 0-100, latency is seconds."
  type = object({
    cpu_percent          = number
    memory_percent       = number
    disk_percent         = number
    free_storage_bytes   = number
    target_latency_p99_s = number
    cloudfront_5xx_rate  = number
  })
  default = {
    cpu_percent          = 80
    memory_percent       = 80
    disk_percent         = 80
    free_storage_bytes   = 5368709120 # 5 GiB
    target_latency_p99_s = 1
    cloudfront_5xx_rate  = 2
  }
}
