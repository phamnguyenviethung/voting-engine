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
