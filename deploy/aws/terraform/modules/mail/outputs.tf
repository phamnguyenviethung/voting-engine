output "smtp_secret_arn" {
  description = "Secret holding {username, password} for the SES SMTP endpoint."
  value       = aws_secretsmanager_secret.smtp.arn
}

output "smtp_host" {
  value = "email-smtp.${data.aws_region.current.name}.amazonaws.com"
}

output "dkim_tokens" {
  description = "CNAME tokens to publish in the domain's DNS to verify it (<token>._domainkey.<domain> -> <token>.dkim.amazonses.com)."
  value       = aws_ses_domain_dkim.this.dkim_tokens
}
