variable "name" {
  description = "Cluster name."
  type        = string
}

variable "kubernetes_version" {
  type = string
}

variable "subnet_ids" {
  description = "Private subnets for the control plane network interfaces and the nodes."
  type        = list(string)
}

variable "kms_key_arn" {
  description = "Key that envelope-encrypts Kubernetes Secrets."
  type        = string
}

variable "endpoint_public_access" {
  description = "Expose the API server on a public endpoint (restricted by public_access_cidrs)."
  type        = bool
}

variable "public_access_cidrs" {
  type = list(string)
}

variable "managed_node_group_enabled" {
  description = "Create the managed node group. LocalStack runs Kubernetes on an existing local node and its node groups never become ACTIVE, so local turns this off."
  type        = bool
}

variable "node_instance_types" {
  type = list(string)
}

variable "node_desired_size" {
  type = number
}

variable "node_min_size" {
  type = number
}

variable "node_max_size" {
  type = number
}

variable "log_retention_days" {
  type    = number
  default = 30
}

variable "logs_kms_key_arn" {
  description = "Key that encrypts the CloudWatch log groups."
  type        = string
}

variable "addons_enabled" {
  description = "Manage vpc-cni, coredns and kube-proxy as EKS add-ons."
  type        = bool
}
