# Run through `lstk terraform` (see `make aws-*`) to target LocalStack; it injects the endpoint overrides.
# Against real AWS this block needs no change.
provider "aws" {
  region = var.region

  default_tags {
    tags = {
      Project     = "votee"
      Environment = var.environment
      ManagedBy   = "terraform"
    }
  }
}

# CloudFront is a global service: its WAF web ACLs must be created in us-east-1 whatever the main region is
provider "aws" {
  alias  = "global"
  region = "us-east-1"

  default_tags {
    tags = {
      Project     = "votee"
      Environment = var.environment
      ManagedBy   = "terraform"
    }
  }
}
