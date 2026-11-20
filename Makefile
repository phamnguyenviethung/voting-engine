COMPOSE  := docker compose -f deploy/docker-compose.yml
GO_DIR   := services/vote-core
JAVA_DIR := services/java
JAVA     ?= $(if $(JAVA_HOME),$(JAVA_HOME)/bin/java,java)

.PHONY: run-finalizer cache-warm java-test java-build run-campaign run-credit run-sync run-sweeper infra-up infra-down infra-reset infra-ps migrate kafka-topics run-api run-relay run-projector cleanup-once reconcile test test-unit vet fmt build

infra-up:
	$(COMPOSE) up -d --wait

infra-down:
	$(COMPOSE) down

infra-reset: ## Destroys local data volumes
	$(COMPOSE) down -v

infra-ps:
	$(COMPOSE) ps

migrate:
	cd $(GO_DIR) && go run ./cmd/vote-migrate

kafka-topics:
	cd $(GO_DIR) && go run ./cmd/vote-worker kafka-topics

run-api: migrate
	cd $(GO_DIR) && go run ./cmd/vote-api

run-relay:
	cd $(GO_DIR) && go run ./cmd/vote-worker outbox-relay

run-projector:
	cd $(GO_DIR) && go run ./cmd/vote-worker ranking-projector

reconcile:
	cd $(GO_DIR) && go run ./cmd/vote-worker ranking-reconcile -all

cleanup-once:
	cd $(GO_DIR) && go run ./cmd/vote-worker idempotency-cleanup -once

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

run-credit: java-build
	cd $(JAVA_DIR) && $(JAVA) -jar credit-service/target/credit-service-0.1.0-SNAPSHOT.jar

run-sync:
	cd $(GO_DIR) && go run ./cmd/vote-worker campaign-sync

run-sweeper:
	cd $(GO_DIR) && go run ./cmd/vote-worker attempt-sweeper

run-finalizer:
	cd $(GO_DIR) && go run ./cmd/vote-worker finalizer

cache-warm:
	cd $(GO_DIR) && go run ./cmd/vote-worker ranking-cache-warm -all
