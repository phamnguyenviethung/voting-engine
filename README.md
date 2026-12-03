# Votee

Votee is a learning-oriented voting engine focused on correctness: vote acceptance under
concurrency, idempotency, quota enforcement, paid voting with a credit reservation saga,
recoverable live rankings and auditable final rankings.

| Service | Stack | Responsibility |
|---|---|---|
| `voting-service` | Go | Voting Core: vote API, idempotency, quota, ledger, paid vote saga, outbox relay, ranking projector, finalizer, campaign sync |
| `campaign-service` | Spring Boot | Campaigns, candidates, rules, lifecycle scheduler |
| `credit-service` | Spring Boot | Credit accounts, reservations, credit ledger |
| `gateway` | Envoy | one public origin (`:8000`): allowlist routing, CORS, edge rate limit |
| PostgreSQL · Kafka · Redis | Docker Compose | source of truth · events · live ranking cache and rate limiting |

Documentation:

- **Study guide** (Vietnamese, Docusaurus): per-service and per-module walkthroughs of design,
  code, database and tests in [`website/`](website/), run with `make docs-install docs-dev`
- [Architecture](docs/architecture.md)
- [HTTP APIs](docs/api.md) (Swagger UI of each service on its port, `/swagger-ui/index.html`) and [event contracts](contracts/events/)
- [Operations runbook](docs/operations.md)
- [Measured performance and recovery](docs/performance.md)
- [Original project brief](VOTE_ENGINE_BRIEF.md)

## Requirements

Docker, Go 1.27+, Java 25 (`JAVA_HOME` must point to a JDK 25; the Maven wrapper downloads Maven).

## Run locally

```bash
make infra-up       # PostgreSQL 17, Kafka, Redis, API gateway (:8000)
make migrate        # Voting Core schema
make kafka-topics   # topics and dead-letter topics
make run-identity   # identity-service on :8083 (separate terminal); admin@votee.local for development
make run-campaign   # campaign-service on :8081 (separate terminal)
make run-credit     # credit-service on :8082 (separate terminal)
make run-payment    # payment-service on :8084, fake payment provider; VOTEE_PAYMENT_ENABLED_PROVIDERS=fake,sepay runs both (separate terminal)
make run-api        # voting-api on :8080, internal API on 127.0.0.1:8090
make run-relay      # outbox → Kafka
make run-projector  # live ranking
make run-sync       # campaign snapshots → Voting Core
make run-finalizer  # final tallies
make run-sweeper    # abandoned paid vote attempts
```

`make run-identity` and `make run-payment` connect to their own PostgreSQL instances initialized from `deploy/postgres/init/<service>/01-init.sql`. On a
volume created before the split into per-service PostgreSQL instances, run `make infra-reset` (it destroys local data) so each
instance initializes its schema cleanly. Flyway migration V2 of credit-service also refuses to run while the credit tables
hold rows.

Clients call the gateway on `http://localhost:8000` (`VOTEE_GATEWAY_PORT`). It serves only the public API and answers
404 for `/internal/**`; every `/internal/**` call between services needs `VOTEE_INTERNAL_TOKEN`
(development value `dev-internal-token-change-me`).

**Everything in containers, only the gateway published among the Votee services:**

```bash
make stack-up      # builds the images and starts the services, workers and gateway (:8000)
make smoke         # full-flow smoke test from inside the stack network
make stack-down
```

API documentation of each service, in development: `http://voting.localhost:8001/swagger-ui/index.html` (also
`campaign`, `credit`, `identity`, `payment`). With the services on the host as above, they also keep their own ports
(`:8080`–`:8084`); that mode is for debugging and does not isolate them.

Host ports avoid clashing with other local services: PostgreSQL `15432` (voting, `VOTEE_VOTING_PG_PORT` / `VOTEE_PG_PORT`), `15433` (campaign), `15434` (credit), `15435` (identity), `15436` (payment),
Kafka `19092`, Redis `16379` (`VOTEE_REDIS_PORT`).

## Run on AWS (LocalStack)

The same system runs on EKS, RDS, MSK, ElastiCache, CloudFront and WAF, defined in Terraform (`deploy/aws`) and a Helm chart
(`deploy/k8s/votee`) and verified on LocalStack. Needs a LocalStack license (the free student plan is enough), `lstk`, Terraform 1.10+,
Helm, kubectl, k3d and the AWS CLI. The study site describes the design (Hạ tầng, "Triển khai trên AWS").

```bash
make aws-bootstrap aws-init aws-apply   # state bucket, then the whole infrastructure
make k8s-kubeconfig k8s-prepare         # cluster access, DNS, Reloader and External Secrets Operator (once)
make k8s-deploy                         # build and import images, run the jobs, start the workloads
make k8s-smoke                          # full-flow smoke test from inside the cluster
make aws-verify-iam k8s-chaos           # IAM isolation of the workloads; pod loss under load
make aws-scan k8s-scan                  # tflint, trivy, kube-linter, kubeconform
```

## Test

```bash
make test        # Go unit + PostgreSQL/Kafka/Redis integration tests
make java-test   # Spring services unit + integration tests
cd voting-service && go test -tags smoke -count=1 ./internal/smoke   # full flow against running services
SMOKE_GATEWAY_URL=http://localhost:8000 go test -tags smoke -count=1 ./internal/smoke   # same, through the gateway
make gateway-validate   # check deploy/gateway/envoy.yaml
```

Load test: see [performance.md](docs/performance.md).
