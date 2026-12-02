terraform {
  required_version = ">= 1.10"

  # The state lives in the bucket of deploy/aws/bootstrap; bucket, key and region come from
  # environments/<environment>.backend.hcl (terraform init -backend-config=...)
  backend "s3" {}

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 5.0"
    }
    random = {
      source  = "hashicorp/random"
      version = "~> 3.6"
    }
  }
}
