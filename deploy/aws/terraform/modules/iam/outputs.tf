output "execution_role_arns" {
  description = "Workload to execution role ARN."
  value       = { for workload, role in aws_iam_role.execution : workload => role.arn }
}

output "task_role_arns" {
  description = "Workload to task role ARN."
  value       = { for workload, role in aws_iam_role.task : workload => role.arn }
}
