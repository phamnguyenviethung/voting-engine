#!/usr/bin/env bash
# Runs the full-flow smoke test (voting-service/internal/smoke) from inside the cluster, like `make smoke` does inside the
# Compose network: the services publish no ports, and `kubectl port-forward` cannot carry the gateway tests (it drops
# the forward whenever Envoy resets a connection on purpose).
# The test binary is compiled for the node architecture, copied into a throw-away pod and run against the Service names.
# The internal token comes from Secrets Manager. Expects KUBECONFIG and the AWS variables its exec plugin needs.
set -euo pipefail

namespace="${NAMESPACE:-votee}"
secret_prefix="${SECRET_PREFIX:-votee-local}"
pod=smoke-runner
kubectl_cmd=(kubectl --insecure-skip-tls-verify -n "$namespace")

cleanup() { "${kubectl_cmd[@]}" delete pod "$pod" --ignore-not-found --wait=true >/dev/null; }
trap cleanup EXIT

arch="$("${kubectl_cmd[@]}" get nodes -o jsonpath='{.items[0].status.nodeInfo.architecture}')"
binary="$(mktemp)"
(cd "$(dirname "$0")/../../../voting-service" && CGO_ENABLED=0 GOOS=linux GOARCH="$arch" go test -tags smoke -c -o "$binary" ./internal/smoke)

token="$(aws secretsmanager get-secret-value --secret-id "$secret_prefix/internal-token" --query SecretString --output text)"

cleanup
# A test client: labelled so the network policies let it reach the services, and compliant with the restricted
# Pod Security Standard the namespace enforces
"${kubectl_cmd[@]}" apply -f - >/dev/null <<MANIFEST
apiVersion: v1
kind: Pod
metadata:
  name: $pod
  labels: { votee.io/test-client: "true" }
spec:
  restartPolicy: Never
  automountServiceAccountToken: false
  securityContext: { runAsNonRoot: true, runAsUser: 10001, seccompProfile: { type: RuntimeDefault } }
  containers:
    - name: runner
      image: alpine:3.23
      command: ["sleep", "3600"]
      securityContext: { allowPrivilegeEscalation: false, capabilities: { drop: [ALL] } }
MANIFEST
"${kubectl_cmd[@]}" wait --for=condition=Ready "pod/$pod" --timeout=120s >/dev/null
"${kubectl_cmd[@]}" cp -c runner "$binary" "$pod:/tmp/smoke.test"
rm -f "$binary"

"${kubectl_cmd[@]}" exec "$pod" -c runner -- env \
  VOTEE_INTERNAL_TOKEN="$token" \
  SMOKE_GATEWAY_URL=http://gateway:8000 \
  SMOKE_IDENTITY_URL=http://identity-service:8083 \
  SMOKE_PAYMENT_URL=http://payment-service:8084 \
  SMOKE_VOTE_INTERNAL_URL=http://voting-api:8090 \
  SMOKE_MAILPIT_URL=http://mailpit:8025 \
  /tmp/smoke.test -test.v -test.count=1
