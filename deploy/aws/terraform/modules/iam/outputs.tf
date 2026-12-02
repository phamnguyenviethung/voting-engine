output "role_arns" {
  description = "Workload to IAM role ARN; annotate the service account with it (eks.amazonaws.com/role-arn)."
  value       = { for workload, role in aws_iam_role.this : workload => role.arn }
}
