output "cloudfront_domain_name" {
  value = aws_cloudfront_distribution.this.domain_name
}

output "alb_dns_name" {
  value = aws_lb.this.dns_name
}

output "target_group_arn" {
  description = "Target group of the gateway; the chart's TargetGroupBinding registers the pods in it."
  value       = aws_lb_target_group.gateway.arn
}

output "web_acl_arn" {
  value = aws_wafv2_web_acl.this.arn
}

output "alb_arn_suffix" {
  value = aws_lb.this.arn_suffix
}

output "target_group_arn_suffix" {
  value = aws_lb_target_group.gateway.arn_suffix
}

output "distribution_id" {
  value = aws_cloudfront_distribution.this.id
}

output "web_acl_name" {
  value = aws_wafv2_web_acl.this.name
}
