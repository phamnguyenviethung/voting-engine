output "vpc_id" {
  value = aws_vpc.this.id
}

output "vpc_cidr" {
  value = aws_vpc.this.cidr_block
}

output "public_subnet_ids" {
  value = [for az in local.azs : aws_subnet.public[az].id]
}

output "private_subnet_ids" {
  value = [for az in local.azs : aws_subnet.private[az].id]
}

output "data_subnet_ids" {
  value = [for az in local.azs : aws_subnet.data[az].id]
}

output "workloads_security_group_id" {
  value = aws_security_group.workloads.id
}

output "db_subnet_group_name" {
  value = aws_db_subnet_group.data.name
}

output "elasticache_subnet_group_name" {
  value = aws_elasticache_subnet_group.data.name
}
