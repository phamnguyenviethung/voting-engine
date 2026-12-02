#!/usr/bin/env python3
"""Render Helm values from `terraform output -json` (stdin): the endpoints and IAM role ARNs Terraform created.

Helm reads JSON as values, so the output needs no YAML library.
Usage: terraform output -json | values-from-terraform.py > values.generated.json
"""
import json
import sys

out = {name: item["value"] for name, item in json.load(sys.stdin).items()}

values = {
    "aws": {"roleArns": out["workload_role_arns"]},
    "edge": {"targetGroupArn": out["gateway_target_group_arn"]},
    "endpoints": {
        "kafkaBrokers": out["kafka_bootstrap_brokers"],
        "redisAddr": f'{out["redis_primary_endpoint"]}:{out["redis_port"]}',
        "databases": {
            context: {
                "host": db["address"],
                "port": db["port"],
                "masterSecret": db["master_secret_arn"],
            }
            for context, db in out["postgres"].items()
        },
    },
}
json.dump(values, sys.stdout, indent=2)
sys.stdout.write("\n")
