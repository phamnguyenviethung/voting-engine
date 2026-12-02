# Alarms on the infrastructure signals that decide whether votes are accepted, plus one dashboard.
# What this module cannot see is the application's own health: outbox lag, consumer lag and ranking lag are
# application metrics (the services expose /metrics for Prometheus), which need a collector this environment does not run.
# Alarms notify an SNS topic; every alarm treats missing data as not breaching, so a metric that is not published
# (as in LocalStack) never raises a false alarm.

data "aws_region" "current" {}

data "aws_caller_identity" "current" {}

# CloudWatch publishes alarms to the topic, so the key policy must let that service use the key
data "aws_iam_policy_document" "topic_key" {
  statement {
    sid       = "AccountAdministration"
    actions   = ["kms:*"]
    resources = ["*"]

    principals {
      type        = "AWS"
      identifiers = ["arn:aws:iam::${data.aws_caller_identity.current.account_id}:root"]
    }
  }

  statement {
    sid       = "CloudWatchAlarms"
    actions   = ["kms:GenerateDataKey*", "kms:Decrypt"]
    resources = ["*"]

    principals {
      type        = "Service"
      identifiers = ["cloudwatch.amazonaws.com"]
    }
  }
}

resource "aws_kms_key" "topic" {
  description         = "Encrypts the alarm topic"
  enable_key_rotation = true
  policy              = data.aws_iam_policy_document.topic_key.json
}

resource "aws_sns_topic" "alarms" {
  name              = "${var.name}-alarms"
  kms_master_key_id = aws_kms_key.topic.arn
}

resource "aws_sns_topic_subscription" "email" {
  count = var.alarm_email == "" ? 0 : 1

  topic_arn = aws_sns_topic.alarms.arn
  protocol  = "email"
  endpoint  = var.alarm_email
}

locals {
  t = var.thresholds

  # name -> alarm definition. Every alarm fires after three consecutive breaching periods.
  regional_alarms = merge(
    {
      for context, id in var.databases : "rds-${context}-cpu" => {
        namespace   = "AWS/RDS", metric = "CPUUtilization", statistic = "Average", period = 60
        dimensions  = { DBInstanceIdentifier = id }, comparison = "GreaterThanThreshold", threshold = local.t.cpu_percent
        description = "CPU of the ${context} database is above ${local.t.cpu_percent}%"
      }
    },
    {
      for context, id in var.databases : "rds-${context}-free-storage" => {
        namespace   = "AWS/RDS", metric = "FreeStorageSpace", statistic = "Minimum", period = 300
        dimensions  = { DBInstanceIdentifier = id }, comparison = "LessThanThreshold", threshold = local.t.free_storage_bytes
        description = "The ${context} database has less than 5 GiB of free storage"
      }
    },
    {
      "redis-cpu" = {
        namespace   = "AWS/ElastiCache", metric = "EngineCPUUtilization", statistic = "Average", period = 60
        dimensions  = { CacheClusterId = "${var.redis_replication_group_id}-001" }, comparison = "GreaterThanThreshold", threshold = local.t.cpu_percent
        description = "Redis engine CPU is above ${local.t.cpu_percent}%"
      }
      "redis-memory" = {
        namespace   = "AWS/ElastiCache", metric = "DatabaseMemoryUsagePercentage", statistic = "Average", period = 60
        dimensions  = { CacheClusterId = "${var.redis_replication_group_id}-001" }, comparison = "GreaterThanThreshold", threshold = local.t.memory_percent
        description = "Redis memory use is above ${local.t.memory_percent}%"
      }
      "alb-target-5xx" = {
        namespace   = "AWS/ApplicationELB", metric = "HTTPCode_Target_5XX_Count", statistic = "Sum", period = 60
        dimensions  = { LoadBalancer = var.alb_arn_suffix }, comparison = "GreaterThanThreshold", threshold = 10
        description = "The gateway answered more than 10 server errors a minute"
      }
      "alb-unhealthy-hosts" = {
        namespace   = "AWS/ApplicationELB", metric = "UnHealthyHostCount", statistic = "Maximum", period = 60
        dimensions  = { LoadBalancer = var.alb_arn_suffix, TargetGroup = var.target_group_arn_suffix }, comparison = "GreaterThanThreshold", threshold = 0
        description = "A gateway pod fails its health check"
      }
    },
    {
      for broker in range(1, var.kafka_broker_count + 1) : "kafka-broker-${broker}-cpu" => {
        namespace   = "AWS/Kafka", metric = "CpuUser", statistic = "Average", period = 60
        dimensions  = { "Cluster Name" = var.kafka_cluster_name, "Broker ID" = tostring(broker) }, comparison = "GreaterThanThreshold", threshold = local.t.cpu_percent
        description = "Kafka broker ${broker} CPU is above ${local.t.cpu_percent}%"
      }
    },
    {
      for broker in range(1, var.kafka_broker_count + 1) : "kafka-broker-${broker}-disk" => {
        namespace   = "AWS/Kafka", metric = "KafkaDataLogsDiskUsed", statistic = "Maximum", period = 300
        dimensions  = { "Cluster Name" = var.kafka_cluster_name, "Broker ID" = tostring(broker) }, comparison = "GreaterThanThreshold", threshold = local.t.disk_percent
        description = "Kafka broker ${broker} data disk is above ${local.t.disk_percent}% full"
      }
    },
  )

  # CloudFront and WAF publish their metrics in us-east-1 only
  global_alarms = {
    "cloudfront-5xx-rate" = {
      namespace   = "AWS/CloudFront", metric = "5xxErrorRate", statistic = "Average", period = 60
      dimensions  = { DistributionId = var.cloudfront_distribution_id, Region = "Global" }, comparison = "GreaterThanThreshold", threshold = local.t.cloudfront_5xx_rate
      description = "More than ${local.t.cloudfront_5xx_rate}% of CloudFront responses are 5xx"
    }
    "waf-blocked-spike" = {
      namespace   = "AWS/WAFV2", metric = "BlockedRequests", statistic = "Sum", period = 60
      dimensions  = { WebACL = var.web_acl_name, Rule = "ALL", Region = "Global" }, comparison = "GreaterThanThreshold", threshold = 5000
      description = "The web ACL blocks more than 5000 requests a minute: an attack, or a rule that is too strict"
    }
  }
}

resource "aws_cloudwatch_metric_alarm" "regional" {
  for_each = local.regional_alarms

  alarm_name          = "${var.name}-${each.key}"
  alarm_description   = each.value.description
  namespace           = each.value.namespace
  metric_name         = each.value.metric
  statistic           = each.value.statistic
  period              = each.value.period
  dimensions          = each.value.dimensions
  comparison_operator = each.value.comparison
  threshold           = each.value.threshold
  evaluation_periods  = 3
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]
  ok_actions          = [aws_sns_topic.alarms.arn]
}

resource "aws_kms_key" "topic_global" {
  provider = aws.global

  description         = "Encrypts the alarm topic of the global alarms"
  enable_key_rotation = true
  policy              = data.aws_iam_policy_document.topic_key.json
}

resource "aws_sns_topic" "alarms_global" {
  provider = aws.global

  name              = "${var.name}-alarms-global"
  kms_master_key_id = aws_kms_key.topic_global.arn
}

resource "aws_cloudwatch_metric_alarm" "global" {
  provider = aws.global
  for_each = local.global_alarms

  alarm_name          = "${var.name}-${each.key}"
  alarm_description   = each.value.description
  namespace           = each.value.namespace
  metric_name         = each.value.metric
  statistic           = each.value.statistic
  period              = each.value.period
  dimensions          = each.value.dimensions
  comparison_operator = each.value.comparison
  threshold           = each.value.threshold
  evaluation_periods  = 3
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms_global.arn]
  ok_actions          = [aws_sns_topic.alarms_global.arn]
}

resource "aws_cloudwatch_dashboard" "this" {
  dashboard_name = var.name

  dashboard_body = jsonencode({
    widgets = [
      for i, w in [
        { title = "Voting database CPU and connections", metrics = [["AWS/RDS", "CPUUtilization", "DBInstanceIdentifier", var.databases["voting"]], [".", "DatabaseConnections", ".", ".", { yAxis = "right" }]] },
        { title = "Voting database free storage", metrics = [["AWS/RDS", "FreeStorageSpace", "DBInstanceIdentifier", var.databases["voting"]]] },
        { title = "Gateway requests and server errors", metrics = [["AWS/ApplicationELB", "RequestCount", "LoadBalancer", var.alb_arn_suffix, { stat = "Sum" }], [".", "HTTPCode_Target_5XX_Count", ".", ".", { stat = "Sum" }]] },
        { title = "Gateway latency p99", metrics = [["AWS/ApplicationELB", "TargetResponseTime", "LoadBalancer", var.alb_arn_suffix, { stat = "p99" }]] },
        { title = "Redis CPU and memory", metrics = [["AWS/ElastiCache", "EngineCPUUtilization", "CacheClusterId", "${var.redis_replication_group_id}-001"], [".", "DatabaseMemoryUsagePercentage", ".", "."]] },
        { title = "Kafka broker CPU and disk", metrics = [["AWS/Kafka", "CpuUser", "Cluster Name", var.kafka_cluster_name, "Broker ID", "1"], [".", "KafkaDataLogsDiskUsed", ".", ".", ".", "."]] },
        ] : {
        type   = "metric"
        x      = (i % 2) * 12
        y      = floor(i / 2) * 6
        width  = 12
        height = 6
        properties = {
          title   = w.title
          region  = data.aws_region.current.name
          view    = "timeSeries"
          stat    = "Average"
          period  = 60
          metrics = w.metrics
        }
      }
    ]
  })
}
