# Same behaviour as the development broker of deploy/docker-compose.yml: topics are created explicitly by
# `voting-worker kafka-topics` (never on first use) and default to 6 partitions.
# One broker per subnet. With fewer than three brokers min.insync.replicas stays at 1, so losing one broker
# does not stop writes; use three AZs where that trade-off is not acceptable.

locals {
  scram        = var.authentication == "scram"
  broker_count = length(var.subnet_ids)
  tls          = var.client_broker_encryption != "PLAINTEXT"
}

resource "aws_security_group" "this" {
  name        = "${var.name}-kafka"
  description = "Kafka brokers"
  vpc_id      = var.vpc_id

  tags = { Name = "${var.name}-kafka" }
}

resource "aws_vpc_security_group_ingress_rule" "plaintext" {
  for_each = { for source, group in var.allowed_security_groups : source => group if var.client_broker_encryption != "TLS" }

  security_group_id            = aws_security_group.this.id
  referenced_security_group_id = each.value
  ip_protocol                  = "tcp"
  from_port                    = 9092
  to_port                      = 9092
}

resource "aws_vpc_security_group_ingress_rule" "tls" {
  for_each = { for source, group in var.allowed_security_groups : source => group if local.tls }

  security_group_id            = aws_security_group.this.id
  referenced_security_group_id = each.value
  ip_protocol                  = "tcp"
  from_port                    = 9094
  to_port                      = 9094
}

# Brokers talk to each other; the rule references the group itself.
resource "aws_vpc_security_group_ingress_rule" "brokers" {
  security_group_id            = aws_security_group.this.id
  referenced_security_group_id = aws_security_group.this.id
  ip_protocol                  = "-1"
}

resource "aws_vpc_security_group_egress_rule" "brokers" {
  security_group_id            = aws_security_group.this.id
  referenced_security_group_id = aws_security_group.this.id
  ip_protocol                  = "-1"
}

resource "aws_msk_configuration" "this" {
  name              = var.name
  kafka_versions    = [var.kafka_version]
  server_properties = <<-EOT
    auto.create.topics.enable=false
    num.partitions=6
    default.replication.factor=${min(local.broker_count, 3)}
    min.insync.replicas=${max(1, min(local.broker_count, 3) - 1)}
  EOT
}

resource "aws_cloudwatch_log_group" "this" {
  name              = "/${var.name}/msk"
  retention_in_days = var.log_retention_days
  kms_key_id        = var.logs_kms_key_arn
}

resource "aws_msk_cluster" "this" {
  cluster_name           = var.name
  kafka_version          = var.kafka_version
  number_of_broker_nodes = local.broker_count

  broker_node_group_info {
    instance_type   = var.instance_type
    client_subnets  = var.subnet_ids
    security_groups = [aws_security_group.this.id]

    storage_info {
      ebs_storage_info {
        volume_size = var.volume_size
      }
    }
  }

  configuration_info {
    arn      = aws_msk_configuration.this.arn
    revision = aws_msk_configuration.this.latest_revision
  }

  encryption_info {
    encryption_at_rest_kms_key_arn = var.kms_key_arn

    encryption_in_transit {
      client_broker = var.client_broker_encryption
      in_cluster    = true
    }
  }

  client_authentication {
    unauthenticated = !local.scram

    dynamic "sasl" {
      for_each = local.scram ? [1] : []

      content {
        scram = true
      }
    }
  }

  logging_info {
    broker_logs {
      cloudwatch_logs {
        enabled   = true
        log_group = aws_cloudwatch_log_group.this.name
      }
    }
  }
}

# One login shared by the services. MSK requires the secret name to start with AmazonMSK_, a customer-managed key, and a
# resource policy that lets the Kafka service read it. Topics keep MSK's default of full access for any authenticated
# user (allow.everyone.if.no.acl.found); per-service ACLs are a further step.
resource "random_password" "scram" {
  count = local.scram ? 1 : 0

  length  = 48
  special = false
}

resource "aws_secretsmanager_secret" "scram" {
  count = local.scram ? 1 : 0

  name                    = "AmazonMSK_${var.name}"
  kms_key_id              = var.secrets_kms_key_arn
  recovery_window_in_days = var.secret_recovery_window_days
}

resource "aws_secretsmanager_secret_version" "scram" {
  count = local.scram ? 1 : 0

  secret_id     = aws_secretsmanager_secret.scram[0].id
  secret_string = jsonencode({ username = "votee", password = random_password.scram[0].result })
}

data "aws_iam_policy_document" "scram" {
  count = local.scram ? 1 : 0

  statement {
    actions   = ["secretsmanager:getSecretValue", "secretsmanager:describeSecret"]
    resources = [aws_secretsmanager_secret.scram[0].arn]

    principals {
      type        = "Service"
      identifiers = ["kafka.amazonaws.com"]
    }
  }
}

resource "aws_secretsmanager_secret_policy" "scram" {
  count = local.scram ? 1 : 0

  secret_arn = aws_secretsmanager_secret.scram[0].arn
  policy     = data.aws_iam_policy_document.scram[0].json
}

resource "aws_msk_scram_secret_association" "this" {
  count = local.scram ? 1 : 0

  cluster_arn     = aws_msk_cluster.this.arn
  secret_arn_list = [aws_secretsmanager_secret.scram[0].arn]

  depends_on = [aws_secretsmanager_secret_version.scram, aws_secretsmanager_secret_policy.scram]
}

check "scram_needs_tls" {
  assert {
    condition     = !local.scram || var.client_broker_encryption == "TLS"
    error_message = "SCRAM authentication needs client_broker_encryption = TLS: the login must not cross the network in clear text."
  }
}
