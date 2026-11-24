COMPOSE  := docker compose -f deploy/docker-compose.yml
GO_DIR   := voting-service
JAVA_DIR := .
DOCS_DIR := website
JAVA     ?= $(if $(JAVA_HOME),$(JAVA_HOME)/bin/java,java)

.PHONY: run-identity run-payment docs-install docs-dev docs-build docs-check run-finalizer cache-warm java-test java-build run-campaign run-credit run-sync run-sweeper infra-up infra-down infra-reset infra-ps migrate kafka-topics run-api run-relay run-projector cleanup-once reconcile test test-unit vet fmt build

infra-up:
	$(COMPOSE) up -d --wait

infra-down:
	$(COMPOSE) down

infra-reset: ## Destroys local data volumes
	$(COMPOSE) down -v

infra-ps:
	$(COMPOSE) ps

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

run-identity: java-build ## identity-service on :8083; creates the development administrator
	cd $(JAVA_DIR) && $(JAVA) -jar identity-service/target/identity-service-0.1.0-SNAPSHOT.jar \
		--votee.identity.bootstrap-admin-email=admin@votee.local --votee.identity.bootstrap-admin-password=admin-password-change-me

run-payment: java-build ## payment-service on :8084 (fake provider)
	cd $(JAVA_DIR) && $(JAVA) -jar payment-service/target/payment-service-0.1.0-SNAPSHOT.jar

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
