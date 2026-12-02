# One customer-managed key per purpose, so a grant on one key never exposes the others.
# No explicit key policy: the default policy delegates access control to IAM, where it is reviewed with every role.

resource "aws_kms_key" "this" {
  for_each = var.keys

  description             = each.value
  enable_key_rotation     = true
  deletion_window_in_days = var.deletion_window_days

  tags = { Name = "${var.name}-${each.key}" }
}

resource "aws_kms_alias" "this" {
  for_each = var.keys

  name          = "alias/${var.name}-${each.key}"
  target_key_id = aws_kms_key.this[each.key].key_id
}
