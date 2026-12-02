locals {
  secret_keys = setunion(var.generated_secrets, keys(var.database_credentials), var.external_secrets)
}

resource "aws_secretsmanager_secret" "this" {
  for_each = local.secret_keys

  name                    = "${var.name}/${each.key}"
  kms_key_id              = var.kms_key_arn
  recovery_window_in_days = var.recovery_window_days
}

# alphanumeric only: the values are embedded in connection URLs and HTTP headers
resource "random_password" "generated" {
  for_each = var.generated_secrets

  length  = 48
  special = false
}

resource "random_password" "database" {
  for_each = var.database_credentials

  length  = 32
  special = false
}

resource "aws_secretsmanager_secret_version" "generated" {
  for_each = var.generated_secrets

  secret_id     = aws_secretsmanager_secret.this[each.key].id
  secret_string = random_password.generated[each.key].result
}

resource "aws_secretsmanager_secret_version" "database" {
  for_each = var.database_credentials

  secret_id = aws_secretsmanager_secret.this[each.key].id
  secret_string = jsonencode({
    username = each.value
    password = random_password.database[each.key].result
  })
}

resource "aws_secretsmanager_secret_version" "external" {
  for_each = var.external_secrets

  secret_id     = aws_secretsmanager_secret.this[each.key].id
  secret_string = "unset"

  lifecycle {
    ignore_changes = [secret_string] # the real value is written outside Terraform
  }
}
