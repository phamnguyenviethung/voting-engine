#!/usr/bin/env python3
"""Checks that every workload's IAM role can read its own secrets and no other secret.

Reads `terraform output -json` on stdin, asks IAM to evaluate each role's policies against every secret and compares the
answer with the secrets the role is meant to read. Exit status 1 on any difference.
Needs the aws CLI with credentials (and the endpoint of LocalStack, when used there) in the environment.
"""
import json
import subprocess
import sys

outputs = {name: item["value"] for name, item in json.load(sys.stdin).items()}
role_arns = outputs["workload_role_arns"]
expected = outputs["workload_secret_arns"]
all_secrets = sorted({arn for arns in expected.values() for arn in arns})


def decision(role_arn: str, secret_arn: str) -> str:
    result = subprocess.run(
        ["aws", "iam", "simulate-principal-policy", "--policy-source-arn", role_arn,
         "--action-names", "secretsmanager:GetSecretValue", "--resource-arns", secret_arn,
         "--query", "EvaluationResults[0].EvalDecision", "--output", "text"],
        capture_output=True, text=True, check=True)
    return result.stdout.strip()


failures = 0
for workload, role_arn in sorted(role_arns.items()):
    own = set(expected.get(workload, []))
    for secret_arn in all_secrets:
        got = decision(role_arn, secret_arn)
        want = "allowed" if secret_arn in own else "implicitDeny"
        if got != want:
            failures += 1
            print(f"FAIL {workload}: {secret_arn.split(':secret:')[-1]} is {got}, expected {want}")
    print(f"ok   {workload}: {len(own)} secret(s) readable, {len(all_secrets) - len(own)} denied")

sys.exit(1 if failures else 0)
