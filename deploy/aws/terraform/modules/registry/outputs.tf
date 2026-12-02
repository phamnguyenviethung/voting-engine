output "repository_arns" {
  description = "Image name to repository ARN."
  value       = { for image, repo in aws_ecr_repository.this : image => repo.arn }
}

output "repository_urls" {
  description = "Image name to repository URL."
  value       = { for image, repo in aws_ecr_repository.this : image => repo.repository_url }
}
