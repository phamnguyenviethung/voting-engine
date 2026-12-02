# Redis only holds the live ranking cache and rate-limit counters. voting-api starts and serves without it
# (voting-service/cmd/voting-api/main.go) and the ranking is rebuilt from PostgreSQL, so there is no snapshot and no
# persistence: losing the cache is a slow path, never data loss.

resource "aws_security_group" "this" {
  name        = "${var.name}-redis"
  description = "Redis cache"
  vpc_id      = var.vpc_id

  tags = { Name = "${var.name}-redis" }
}

resource "aws_vpc_security_group_ingress_rule" "workloads" {
  for_each = var.allowed_security_groups

  security_group_id            = aws_security_group.this.id
  referenced_security_group_id = each.value
  ip_protocol                  = "tcp"
  from_port                    = 6379
  to_port                      = 6379
}

resource "aws_elasticache_replication_group" "this" {
  replication_group_id = var.name
  description          = "Live ranking cache and rate limiting"

  engine         = "redis"
  engine_version = "7.1"
  node_type      = var.node_type

  num_cache_clusters         = var.node_count
  automatic_failover_enabled = var.node_count > 1
  multi_az_enabled           = var.node_count > 1

  subnet_group_name  = var.subnet_group_name
  security_group_ids = [aws_security_group.this.id]

  at_rest_encryption_enabled = true
  kms_key_id                 = var.kms_key_arn
  transit_encryption_enabled = var.transit_encryption_enabled

  snapshot_retention_limit   = 0
  auto_minor_version_upgrade = true

  lifecycle {
    # The port is the engine default (6379) and is never configured. LocalStack assigns a different port to every
    # replication group, which would otherwise show up as a change that forces replacement on each plan.
    ignore_changes = [port]
  }
}
