#!/usr/bin/env bash
# Replaces gateway, voting-api and identity-service pods one at a time while a pod inside the cluster keeps requesting
# the public API, and fails when too many requests are lost. Checks that rolling out, restarting or losing a pod does not
# interrupt service. Expects KUBECONFIG and the AWS variables its exec plugin needs.
set -euo pipefail

namespace="${NAMESPACE:-votee}"
duration="${DURATION:-60}"          # seconds
interval="${INTERVAL:-10}"          # seconds between pod deletions
max_failure_percent="${MAX_FAILURE_PERCENT:-1}"
pod=chaos-probe
kubectl_cmd=(kubectl --insecure-skip-tls-verify -n "$namespace")

cleanup() { "${kubectl_cmd[@]}" delete pod "$pod" --ignore-not-found --wait=true >/dev/null; }
trap cleanup EXIT
cleanup

# one request every 100 ms to the gateway itself and, through it, to voting-api
"${kubectl_cmd[@]}" run "$pod" --image=alpine:3.23 --restart=Never --command -- sh -c "
  ok=0; fail=0; end=\$(( \$(date +%s) + $duration ))
  while [ \$(date +%s) -lt \$end ]; do
    for path in /healthz /v1/pow/challenge; do
      if wget -q -T 2 -O /dev/null http://gateway:8000\$path; then ok=\$((ok+1)); else fail=\$((fail+1)); fi
    done
    sleep 0.1
  done
  echo \"\$ok \$fail\" > /tmp/result; sleep 3600" >/dev/null
"${kubectl_cmd[@]}" wait --for=condition=Ready "pod/$pod" --timeout=120s >/dev/null

end=$(( $(date +%s) + duration ))
while [ "$(date +%s)" -lt $((end - interval)) ]; do
  for app in gateway voting-api identity-service; do
    victim="$("${kubectl_cmd[@]}" get pods -l "app.kubernetes.io/name=$app" -o jsonpath='{.items[0].metadata.name}')"
    echo "deleting $victim"
    "${kubectl_cmd[@]}" delete pod "$victim" --wait=false >/dev/null
    sleep "$interval"
  done
done

until "${kubectl_cmd[@]}" exec "$pod" -- test -s /tmp/result 2>/dev/null; do sleep 2; done
read -r ok fail < <("${kubectl_cmd[@]}" exec "$pod" -- cat /tmp/result)
total=$((ok + fail))
percent="$(awk -v f="$fail" -v t="$total" 'BEGIN { printf "%.2f", t ? 100 * f / t : 100 }')"
echo "requests: $total, failed: $fail ($percent%), allowed: $max_failure_percent%"
awk -v p="$percent" -v m="$max_failure_percent" 'BEGIN { exit (p <= m) ? 0 : 1 }'
