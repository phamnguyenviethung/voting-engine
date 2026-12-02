#!/usr/bin/env bash
# Tags the locally built votee/<workload>:dev images with the current git SHA and pushes them to the ECR repositories
# Terraform created (tags are immutable, so an image that is already there is skipped).
# Expects terraform output on stdin as JSON and AWS credentials/endpoint in the environment (make aws-push-images).
set -euo pipefail

tag="${IMAGE_TAG:-$(git rev-parse --short HEAD)}"
outputs="$(cat)"
repos="$(python3 -I -c 'import json,sys; [print(k, v) for k, v in json.loads(sys.argv[1])["ecr_repository_urls"]["value"].items()]' "$outputs")"
registry="$(echo "$repos" | head -1 | awk '{print $2}' | cut -d/ -f1)"

aws ecr get-login-password | docker login --username AWS --password-stdin "$registry" >/dev/null

echo "$repos" | while read -r name url; do
  if aws ecr describe-images --repository-name "${url#*/}" --image-ids imageTag="$tag" >/dev/null 2>&1; then
    echo "skip   $name:$tag (already in ECR)"
    continue
  fi
  docker tag "votee/$name:dev" "$url:$tag"
  docker push -q "$url:$tag" >/dev/null
  echo "pushed $name:$tag"
done
