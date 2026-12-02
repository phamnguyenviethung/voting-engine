output "secret_arns" {
  description = "Secret key to ARN."
  value       = { for key, secret in aws_secretsmanager_secret.this : key => secret.arn }
}
