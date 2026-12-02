# Backend of the local environment (LocalStack). The bucket is created by deploy/aws/bootstrap.
bucket       = "votee-local-tfstate-000000000000"
key          = "votee/terraform.tfstate"
region       = "us-east-1"
encrypt      = true
kms_key_id   = "alias/votee-local-tfstate"
use_lockfile = true
