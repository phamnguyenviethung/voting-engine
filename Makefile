COMPOSE  := docker compose -f deploy/docker-compose.yml
STACK    := $(COMPOSE) -f deploy/docker-compose.stack.yml
GO_DIR   := voting-service
JAVA_DIR := .
DOCS_DIR := website
JAVA     ?= $(if $(JAVA_HOME),$(JAVA_HOME)/bin/java,java)
# Production: the Compose project of deploy/docker-compose.prod.yml with the settings of deploy/prod.env. The development
# secrets exported below would win over that file, so they are taken out of the environment.
PROD     := env -u VOTEE_INTERNAL_TOKEN -u VOTEE_PAYMENT_FAKE_PROVIDER_SECRET docker compose --env-file deploy/prod.env \
            -f deploy/docker-compose.yml -f deploy/docker-compose.stack.yml -f deploy/docker-compose.prod.yml
VOTING_WORKERS := outbox-relay ranking-projector campaign-sync finalizer attempt-sweeper idempotency-cleanup outbox-cleanup \
            integrity-ingest integrity-scan
PROD_APPS := caddy gateway voting-api $(VOTING_WORKERS) campaign-service credit-service identity-service payment-service

# Secret for /internal/**; every service started from here gets it. Change it outside development.
VOTEE_INTERNAL_TOKEN ?= dev-internal-token-change-me
export VOTEE_INTERNAL_TOKEN

# Signs the webhooks of the fake payment provider; payment-service does not run the fake without it.
VOTEE_PAYMENT_FAKE_PROVIDER_SECRET ?= dev-fake-provider-secret-change-me
export VOTEE_PAYMENT_FAKE_PROVIDER_SECRET

.PHONY: prod-env prod-up prod-deploy prod-down prod-ps prod-logs prod-backup prod-restore asn-download stack-up stack-down stack-logs stack-ps smoke gateway-validate gateway-logs gateway-stats run-identity run-payment sepay-listen docs-install docs-dev docs-build docs-check run-finalizer cache-warm java-test java-build run-campaign run-credit run-sync run-sweeper infra-up infra-down infra-reset infra-ps migrate kafka-topics run-api run-relay run-projector cleanup-once reconcile test test-unit vet fmt build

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

prod-env: ## Creates deploy/prod.env with random secrets (never overwrites it)
	sh deploy/prod-env.sh

prod-up: ## Builds the images and starts production: HTTPS on VOTEE_DOMAIN, nothing else published
	$(PROD) up -d --build --wait

prod-deploy: ## Rebuilds and restarts one service only: make prod-deploy SERVICE=payment-service, or SERVICE=voting for the Go processes
	@test -n "$(SERVICE)" || { echo "usage: make prod-deploy SERVICE=<service>"; exit 1; }
ifeq ($(SERVICE),voting)
	$(PROD) up -d --build --wait voting-api $(VOTING_WORKERS)   # with its dependencies: the migration runs first
else
	$(PROD) up -d --build --no-deps --wait $(SERVICE)
endif

prod-down: ## Stops production; the volumes stay
	$(PROD) down

prod-ps:
	$(PROD) ps

prod-logs: ## All logs, or one service: make prod-logs SERVICE=payment-service
	$(PROD) logs -f --tail 100 $(SERVICE)

prod-backup: ## One backup of the five databases now
	$(PROD) exec backup sh /backup.sh

prod-restore: ## Replaces the databases with a backup: make prod-restore BACKUP=20261223T120000Z
	@test -n "$(BACKUP)" || { echo "usage: make prod-restore BACKUP=<directory in the backup folder>"; exit 1; }
	$(PROD) stop $(PROD_APPS)
	$(PROD) run --rm --no-deps -v "$(CURDIR)/deploy/postgres/restore.sh:/restore.sh:ro" --entrypoint sh backup /restore.sh $(BACKUP)
	$(PROD) up -d --wait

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
