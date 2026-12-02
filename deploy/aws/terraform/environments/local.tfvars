environment                 = "local"
secret_recovery_window_days = 0
ecr_force_delete            = true

# Smallest footprint: every instance runs as a container on the developer machine
database_instance_class        = "db.t4g.micro"
voting_database_instance_class = "db.t4g.micro"
database_multi_az              = false
database_backup_retention_days = 1
database_deletion_protection   = false
redis_node_type                = "cache.t4g.micro"
redis_node_count               = 1
kafka_instance_type            = "kafka.t3.small"
kafka_volume_size              = 10

# The services connect without TLS today (plain Redis client, plain Kafka client, sslmode=disable); the local
# environment mirrors that. Closing these gaps needs client changes, not infrastructure changes.
database_force_ssl             = false
redis_transit_encryption       = false
kafka_client_broker_encryption = "PLAINTEXT"
kafka_authentication           = "unauthenticated" # LocalStack MSK has no SASL

# The workloads run on the single k3d node behind the LocalStack EKS endpoint, so there is no managed node group
eks_managed_node_group_enabled = false

edge_deletion_protection = false

# LocalStack accepts but does not apply Performance Insights and enhanced monitoring (it reports the old values back),
# which would show as a change on every plan
database_performance_insights = false
database_monitoring_interval  = 0

# No domain and no CloudFront prefix list in LocalStack
edge_allow_plain_http       = true
edge_restrict_to_cloudfront = false
