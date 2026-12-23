COMPOSE  := docker compose -f deploy/docker-compose.yml
STACK    := $(COMPOSE) -f deploy/docker-compose.stack.yml
GO_DIR   := voting-service
JAVA_DIR := .
DOCS_DIR := website
JAVA     ?= $(if $(JAVA_HOME),$(JAVA_HOME)/bin/java,java)
AWS_DIR  := deploy/aws/terraform
# `lstk terraform` runs Terraform against LocalStack (needs `lstk start` and a LocalStack login)
TF_LOCAL := lstk terraform -chdir=$(AWS_DIR)

# Kubernetes on LocalStack EKS: `kubectl`/`helm` reach the cluster through the EKS endpoint, which presents a
# self-signed certificate and authenticates with the aws CLI (test credentials)
K8S_DIR        := deploy/k8s
K8S_NAMESPACE  := votee
K8S_KUBECONFIG := $(CURDIR)/$(K8S_DIR)/kubeconfig.local
K8S_CLUSTER    := votee-local
K3D_CLUSTER    ?= votee-spike
K8S_ENV        := KUBECONFIG=$(K8S_KUBECONFIG) AWS_ACCESS_KEY_ID=test AWS_SECRET_ACCESS_KEY=test AWS_DEFAULT_REGION=us-east-1 AWS_ENDPOINT_URL=http://localhost:4566
KUBECTL_LOCAL  := $(K8S_ENV) kubectl --insecure-skip-tls-verify
HELM_LOCAL     := $(K8S_ENV) helm --kube-insecure-skip-tls-verify
# Images are tagged with the git SHA (dirty trees get a suffix), like the immutable ECR tags
IMAGE_TAG      ?= $(shell git rev-parse --short HEAD)$(shell git diff --quiet HEAD -- || echo -dirty)
K8S_IMAGES     := voting-api voting-worker voting-migrate campaign-service credit-service identity-service payment-service

# Secret for /internal/**; every service started from here gets it. Change it outside development.
VOTEE_INTERNAL_TOKEN ?= dev-internal-token-change-me
export VOTEE_INTERNAL_TOKEN

# Signs the webhooks of the fake payment provider; payment-service does not run the fake without it.
VOTEE_PAYMENT_FAKE_PROVIDER_SECRET ?= dev-fake-provider-secret-change-me
export VOTEE_PAYMENT_FAKE_PROVIDER_SECRET

.PHONY: aws-fmt aws-validate aws-bootstrap aws-init aws-plan aws-apply aws-destroy aws-push-images aws-verify-iam aws-scan k8s-scan k8s-images-build k8s-lint k8s-restart k8s-namespace k8s-chaos k8s-kubeconfig k8s-values k8s-images-load k8s-prepare k8s-deploy k8s-smoke k8s-destroy asn-download stack-up stack-down stack-logs stack-ps smoke gateway-validate gateway-logs gateway-stats run-identity run-payment sepay-listen docs-install docs-dev docs-build docs-check run-finalizer cache-warm java-test java-build run-campaign run-credit run-sync run-sweeper infra-up infra-down infra-reset infra-ps migrate kafka-topics run-api run-relay run-projector cleanup-once reconcile test test-unit vet fmt build

aws-fmt: ## Format the Terraform code
	terraform -chdir=$(AWS_DIR) fmt -recursive
	terraform -chdir=deploy/aws/bootstrap fmt

aws-validate: ## Check the Terraform code without any cloud or LocalStack (formatting and syntax)
	terraform -chdir=$(AWS_DIR) fmt -recursive -check
	terraform -chdir=$(AWS_DIR) init -backend=false -input=false
	terraform -chdir=$(AWS_DIR) validate
	terraform -chdir=deploy/aws/bootstrap fmt -check
	terraform -chdir=deploy/aws/bootstrap init -backend=false -input=false
	terraform -chdir=deploy/aws/bootstrap validate

# The state lives in S3 (bucket from `make aws-bootstrap`); the backend settings of the environment are in a file
AWS_ENV ?= local

aws-bootstrap: ## Creates the state bucket (once per environment; its own state stays local)
	lstk terraform -chdir=deploy/aws/bootstrap init -input=false
	lstk terraform -chdir=deploy/aws/bootstrap apply -var-file=$(AWS_ENV).tfvars

aws-init:
	$(TF_LOCAL) init -input=false -backend-config=environments/$(AWS_ENV).backend.hcl

aws-plan: aws-init
	$(TF_LOCAL) plan -var-file=environments/$(AWS_ENV).tfvars

aws-apply: aws-init ## Creates the AWS resources in LocalStack
	$(TF_LOCAL) apply -var-file=environments/$(AWS_ENV).tfvars

aws-destroy: ## Removes everything aws-apply created
	$(TF_LOCAL) destroy -var-file=environments/$(AWS_ENV).tfvars

aws-push-images: ## Pushes the locally built votee/*:dev images to the ECR repositories, tagged with the git SHA
	$(TF_LOCAL) output -json | $(K8S_ENV) IMAGE_TAG=$(IMAGE_TAG) deploy/aws/scripts/push-images.sh

aws-scan: ## tflint and trivy on the Terraform code (medium severity and above fails)
	cd $(AWS_DIR) && tflint --init && tflint --recursive
	trivy config --severity MEDIUM,HIGH,CRITICAL --exit-code 1 --quiet deploy/aws

aws-verify-iam: ## Checks that every workload role reads its own secrets and no others (IAM policy simulation)
	$(TF_LOCAL) output -json | $(K8S_ENV) python3 -I deploy/aws/scripts/verify-iam-isolation.py

k8s-lint: ## Lints and renders the chart for the local and AWS environments, without a cluster
	for env in local aws; do \
		helm lint $(K8S_DIR)/votee -f $(K8S_DIR)/values-$$env.yaml -f $(K8S_DIR)/testdata/values-ci.yaml || exit 1; \
		helm template votee $(K8S_DIR)/votee -f $(K8S_DIR)/values-$$env.yaml -f $(K8S_DIR)/testdata/values-ci.yaml \
			--set-file gateway.config=deploy/gateway/envoy.yaml >/dev/null || exit 1; \
	done

k8s-scan: ## kube-linter and kubeconform on the rendered chart, for the local and AWS environments
	for env in local aws; do \
		helm template votee $(K8S_DIR)/votee -f $(K8S_DIR)/values-$$env.yaml -f $(K8S_DIR)/testdata/values-ci.yaml \
			--set-file gateway.config=deploy/gateway/envoy.yaml > $(CURDIR)/$(K8S_DIR)/.rendered-$$env.yaml || exit 1; \
		kube-linter lint $(K8S_DIR)/.rendered-$$env.yaml || exit 1; \
		kubeconform -strict -summary -ignore-missing-schemas $(K8S_DIR)/.rendered-$$env.yaml || exit 1; \
	done; rm -f $(K8S_DIR)/.rendered-*.yaml

k8s-chaos: ## Replaces gateway and voting-api pods under load and reports the request failure rate
	$(K8S_ENV) deploy/k8s/scripts/chaos.sh

k8s-kubeconfig: ## Writes the kubeconfig of the LocalStack EKS cluster
	$(K8S_ENV) lstk aws eks update-kubeconfig --name $(K8S_CLUSTER) --kubeconfig $(K8S_KUBECONFIG)

k8s-values: ## Renders Helm values (endpoints, IAM role ARNs) from the Terraform outputs
	$(TF_LOCAL) output -json | python3 -I $(K8S_DIR)/scripts/values-from-terraform.py > $(K8S_DIR)/values.generated.json

k8s-images-build: ## Builds the seven images from the current source (layer cache makes an unchanged tree fast)
	docker build -q -f deploy/docker/go.Dockerfile --target voting-api -t votee/voting-api:dev .
	docker build -q -f deploy/docker/go.Dockerfile --target voting-worker -t votee/voting-worker:dev .
	docker build -q -f deploy/docker/go.Dockerfile --target voting-migrate -t votee/voting-migrate:dev .
	for module in campaign-service credit-service identity-service payment-service; do \
		docker build -q -f deploy/docker/spring.Dockerfile --build-arg MODULE=$$module -t votee/$$module:dev . || exit 1; \
	done

k8s-images-load: k8s-images-build ## Tags the locally built images with IMAGE_TAG and imports them into the k3d node behind the LocalStack EKS endpoint
	for image in $(K8S_IMAGES); do docker tag votee/$$image:dev votee/$$image:$(IMAGE_TAG) || exit 1; done
	k3d image import $(addprefix votee/,$(addsuffix :$(IMAGE_TAG),$(K8S_IMAGES))) -c $(K3D_CLUSTER)

k8s-prepare: ## One-time cluster setup: DNS for *.localhost.localstack.cloud, Reloader and External Secrets Operator
	$(KUBECTL_LOCAL) apply -f $(K8S_DIR)/local/coredns-custom.yaml
	$(KUBECTL_LOCAL) -n kube-system rollout restart deploy/coredns
	$(HELM_LOCAL) repo add external-secrets https://charts.external-secrets.io
	$(HELM_LOCAL) repo add stakater https://stakater.github.io/stakater-charts
	$(HELM_LOCAL) upgrade --install reloader stakater/reloader -n reloader --create-namespace --wait
	$(HELM_LOCAL) upgrade --install external-secrets external-secrets/external-secrets -n external-secrets --create-namespace \
		--set installCRDs=true --set 'extraEnv[0].name=AWS_SECRETSMANAGER_ENDPOINT' --set 'extraEnv[0].value=http://host.docker.internal:4566' --wait

# The namespace enforces the restricted Pod Security Standard: no root, no privilege escalation, all capabilities dropped
k8s-namespace:
	$(KUBECTL_LOCAL) create namespace $(K8S_NAMESPACE) --dry-run=client -o yaml | $(KUBECTL_LOCAL) apply -f -
	$(KUBECTL_LOCAL) label namespace $(K8S_NAMESPACE) --overwrite \
		pod-security.kubernetes.io/enforce=restricted pod-security.kubernetes.io/audit=restricted pod-security.kubernetes.io/warn=restricted

k8s-restart: ## Restarts every workload (after re-importing images under an unchanged dirty tag)
	$(KUBECTL_LOCAL) -n $(K8S_NAMESPACE) rollout restart deployment

k8s-deploy: k8s-images-load k8s-values k8s-namespace ## Installs or upgrades the Votee release (jobs first, then workloads)
	$(HELM_LOCAL) upgrade --install votee $(K8S_DIR)/votee -n $(K8S_NAMESPACE) --wait --timeout 15m \
		--set image.tag=$(IMAGE_TAG) \
		-f $(K8S_DIR)/values-local.yaml -f $(K8S_DIR)/values.generated.json \
		--set-file gateway.config=deploy/gateway/envoy.yaml \
		$(foreach ctx,voting campaign credit identity payment,--set-file dbBootstrap.sql.$(ctx)=deploy/postgres/init/$(ctx)/01-init.sql)

k8s-smoke: ## Full-flow smoke test against the release in the cluster
	$(K8S_ENV) deploy/k8s/scripts/smoke.sh

k8s-destroy: ## Removes the release and its namespace
	-$(HELM_LOCAL) uninstall votee -n $(K8S_NAMESPACE)
	-$(KUBECTL_LOCAL) delete namespace $(K8S_NAMESPACE)

infra-up:
	$(COMPOSE) up -d --wait

infra-down:
	$(COMPOSE) down

infra-reset: ## Destroys local data volumes
	$(COMPOSE) down -v

infra-ps:
	$(COMPOSE) ps

stack-up: ## Everything in containers: of the Votee services only the gateway (:8000) is published
	$(STACK) up -d --build --wait

stack-down:
	$(STACK) down

stack-ps:
	$(STACK) ps

stack-logs:
	$(STACK) logs -f --tail 100

smoke: ## Full-flow smoke test from inside the stack network (needs make stack-up)
	$(STACK) run --rm smoke

gateway-validate: ## Check deploy/gateway/envoy.yaml with the Envoy image of the compose file
	$(STACK) run --rm --no-deps gateway --mode validate -c /etc/envoy/envoy.yaml

gateway-logs:
	$(COMPOSE) logs -f gateway

gateway-stats: ## Envoy counters (admin interface is not published)
	$(COMPOSE) exec gateway bash -c "exec 3<>/dev/tcp/127.0.0.1/9901; printf 'GET /stats HTTP/1.1\\r\\nHost: localhost\\r\\nConnection: close\\r\\n\\r\\n' >&3; cat <&3"

migrate:
	cd $(GO_DIR) && go run ./cmd/voting-migrate

kafka-topics:
	cd $(GO_DIR) && go run ./cmd/voting-worker kafka-topics

run-api: migrate
	cd $(GO_DIR) && go run ./cmd/voting-api

run-relay:
	cd $(GO_DIR) && go run ./cmd/voting-worker outbox-relay

run-projector:
	cd $(GO_DIR) && go run ./cmd/voting-worker ranking-projector

reconcile:
	cd $(GO_DIR) && go run ./cmd/voting-worker ranking-reconcile -all

cleanup-once:
	cd $(GO_DIR) && go run ./cmd/voting-worker idempotency-cleanup -once
	cd $(GO_DIR) && go run ./cmd/voting-worker outbox-cleanup -once

test: ## Unit + PostgreSQL/Kafka integration tests (requires `make infra-up`)
	cd $(GO_DIR) && go test -race -count=1 ./...

test-unit:
	cd $(GO_DIR) && go test -race -short ./...

vet:
	cd $(GO_DIR) && go vet ./...

fmt:
	cd $(GO_DIR) && gofmt -l -w .

build:
	cd $(GO_DIR) && go build -o bin/ ./cmd/...

java-test: ## Spring services tests (requires `make infra-up`)
	cd $(JAVA_DIR) && ./mvnw -B -q install

java-build:
	cd $(JAVA_DIR) && ./mvnw -B -q install -DskipTests

run-campaign: java-build
	cd $(JAVA_DIR) && $(JAVA) -jar campaign-service/target/campaign-service-0.1.0-SNAPSHOT.jar

run-identity: java-build ## identity-service on :8083; creates the development administrator; mail goes to Mailpit (:18025)
	cd $(JAVA_DIR) && $(JAVA) -jar identity-service/target/identity-service-0.1.0-SNAPSHOT.jar \
		--votee.identity.bootstrap-admin-email=admin@votee.local --votee.identity.bootstrap-admin-password=admin-password-change-me \
		--votee.identity.mail.provider=smtp --spring.mail.host=localhost --spring.mail.port=11025

run-payment: java-build ## payment-service on :8084; VOTEE_PAYMENT_ENABLED_PROVIDERS=fake,sepay runs both (default: fake only)
	cd $(JAVA_DIR) && VOTEE_PAYMENT_FAKE_PROVIDER_ENABLED=true $(JAVA) -jar payment-service/target/payment-service-0.1.0-SNAPSHOT.jar

asn-download: ## Download the public-domain ip2asn database (iptoasn.com) to deploy/asn/ for VOTEE_ASN_DB
	curl -fsSL https://iptoasn.com/data/ip2asn-combined.tsv.gz | gunzip > deploy/asn/ip2asn-combined.tsv

sepay-listen: ## Streams SePay sandbox IPNs to the local payment-service (needs `sepay login`, see docs/operations.md)
	sepay pg ipn listen --forward localhost:8084/v1/webhooks/sepay --print

run-credit: java-build
	cd $(JAVA_DIR) && $(JAVA) -jar credit-service/target/credit-service-0.1.0-SNAPSHOT.jar

run-sync:
	cd $(GO_DIR) && go run ./cmd/voting-worker campaign-sync

run-sweeper:
	cd $(GO_DIR) && go run ./cmd/voting-worker attempt-sweeper

run-finalizer:
	cd $(GO_DIR) && go run ./cmd/voting-worker finalizer

cache-warm:
	cd $(GO_DIR) && go run ./cmd/voting-worker ranking-cache-warm -all

docs-install: ## Study docs site dependencies (Node 22)
	cd $(DOCS_DIR) && npm ci

docs-dev: ## Study docs on http://localhost:3000 with hot reload
	cd $(DOCS_DIR) && npm start

docs-check: ## Every repo path and test name referenced by the docs exists
	cd $(DOCS_DIR) && npm run check-paths

docs-build: docs-check ## Static build; fails on broken links
	cd $(DOCS_DIR) && npm run build
