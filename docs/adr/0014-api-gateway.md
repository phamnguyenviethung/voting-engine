# ADR-0014: API gateway

- Status: Accepted. Implemented with Envoy in `deploy/gateway/envoy.yaml` (2026-11-25)
- Date: 2026-11-25

## Context
Clients would have to call five origins (voting-api `:8080`, campaign `:8081`, credit `:8082`,
identity `:8083`, payment `:8084`). No service has CORS, so a browser cannot call any of them from
another origin, and the httpOnly guest cookie issued by identity-service ([ADR-0010](0010-identity-access-and-guests.md))
would not be sent to the other services. The `/internal/**` endpoints of the four Spring services
(key rotation, refunds, the fake payment provider, the package catalog) listen on the same port as
the public API and rely on "network-restricted" with nothing enforcing it.

## Decision
- **One public origin** in front of all five services: an Envoy gateway, declared statically in
  `deploy/gateway/envoy.yaml` and run by `deploy/docker-compose.yml` (default `:8000`,
  `VOTEE_GATEWAY_PORT`). No code and no new Maven module.
- **Allowlist, default deny.** Every public route is listed with its method and an anchored path
  pattern; anything else, including every `/internal/**` path and the Swagger/actuator endpoints, is
  a 404 produced by the gateway. Escaped slashes (`%2F`) are rejected and paths are normalized, so
  `/internal` cannot be reached through a different spelling.
- **The gateway does not authenticate.** Tokens are still verified by each service against the
  identity JWKS (ADR-0010). A second verification at the edge would duplicate it and make the
  gateway a part of the access policy. The gateway adds no identity headers.
- **Edge policies only:** CORS for a fixed list of origins (credentials allowed, so the guest cookie
  works), a per-route timeout (vote 10 s, ranking 3 s, others 15 s), a 64 KiB body limit (1 MiB for
  webhooks), `x-request-id` on every request and response, security headers, a JSON access log, and a
  rate limit per client address (100 req/s, burst 200) plus a ceiling for the instance. Since
  [ADR-0015](0015-identity-verification-and-abuse-limits.md) a client is an IPv4 address or an IPv6 /64, and
  identity routes have smaller buckets of their own. The vote
  limiter per actor in voting-api stays: it limits a person, the gateway limits an address.
- **Retries:** only `GET`, once, on connection failure or reset. A `POST` (vote, order, login,
  webhook) is never retried by the gateway. A retried vote is safe only because the client holds the
  `Idempotency-Key` ([ADR-0003](0003-idempotency.md)); the client decides when to resend.
- **`GET /v1/campaigns/{id}/packages` is served by payment-service** (the customer catalog: active
  packages). campaign-service has the same path for administrators (all packages); the gateway
  cannot publish both. Creating and updating packages (`POST`/`PUT`) go to campaign-service.
- Bodies and `Set-Cookie`, `Retry-After`, `Idempotency-Key` and `Idempotent-Replayed` headers pass
  through untouched; the payment webhook signature is computed over the raw body.
- **Isolation.** The gateway being the only door is enforced by the network, not by convention. `make stack-up`
  (`deploy/docker-compose.stack.yml`) runs every service and worker in containers of one private network and publishes
  only the gateway among the Votee services (the infrastructure keeps the host ports of `deploy/docker-compose.yml`); the gateway resolves services by name (Docker DNS; with the services on the host, `extra_hosts`
  points the same names at the host, which is a debugging mode and not isolated). Images: `deploy/docker/spring.Dockerfile`
  (one per module) and `deploy/docker/go.Dockerfile` (voting-api, workers and the migration in one image).
- **Internal token.** `/internal/**` was open on the Spring services (and credit-service had no filter at all). It now
  needs `X-Votee-Internal-Token` = `votee.internal.token` on all four Spring services (`platform-common`,
  `InternalAuthFilter`) and on voting-api's internal listener; a service does not start without it. Callers add the
  header: payment-service (campaign catalog, credit refunds), credit-service (voting resolution), voting-api (credit
  reservations), the smoke test and `voting-load`. It is a shared secret, not a per-caller identity; it protects against
  anything that reaches a service port without being one of the services.
- **API documentation (development).** The gateway has a second listener on `:8001`, published as `127.0.0.1:8001`,
  which maps `<service>.localhost` to the documentation paths of that service only (Swagger UI and OpenAPI). Requests for
  `/v1/**` on it go back to the public listener, so "Try it out" meets the same allowlist and limits.
- **Public read pages.** campaign-service serves `GET /v1/public/campaigns` (keyset-paged listing) and
  `GET /v1/public/campaigns/{id}` without a token; `DRAFT` and cancelled campaigns do not exist there. They are a
  separate controller under `/v1/public/**` rather than a relaxed `/v1/campaigns/**` because the authentication filter
  matches by path, not by method: making the admin path public would open the write endpoints. voting-api adds
  `GET /v1/campaigns/{id}/me/quota` (the caller's remaining free and paid votes) and names in the rankings, taken from
  the campaign snapshot and cached for a few seconds in the process.
- Errors produced by the gateway (413, 429, 503, 504 and the 404 of an unknown route) use the same
  `{ "error": { "code", "message" } }` shape as the services.

## Alternatives considered
- **Spring Cloud Gateway.** Fits the Java stack and filters are plain code, but it adds a JVM
  (start-up, memory, GC pauses) to the hottest path of the system and a sixth Maven module, for
  policies that need no code.
- **Traefik.** Simpler configuration, but less control over per-route retry and rate limiting.
- **CORS in every service.** Repeats the same filter five times and does nothing for `/internal/**`
  or the single cookie origin.
- **JWT verification in the gateway.** Rejected above; it would also tie the gateway to the signing
  key rotation of identity-service.

## Consequences
- Frontends and payment providers use one base URL; the API of each service is unchanged and the
  direct ports keep working.
- The allowlist must follow the services: a new public endpoint needs a route in `envoy.yaml`, or it
  answers 404 through the gateway. The smoke test calls through the gateway and checks that every
  route reaches the right service.
- `/internal/**` is closed at the gateway, behind the token, and (in the stack) unreachable from outside the network.
  In the host mode the service ports are open on the machine, so that mode is only for development.
- The gateway is one more hop and a single point of failure. It holds no state, so production runs
  several replicas behind a load balancer. The address rate limit is per replica; an exact global
  limit would need a rate-limit service backed by Redis.
- CORS origins live in the configuration file and change by editing it. TLS terminates in front of
  the gateway; `votee.identity.cookie-secure` must be on when it does.
- There is no active health checking or outlier detection: each service has one instance, and with
  one endpoint ejecting it would only turn a slow service into a dead one. Both become useful with
  several instances per service.
- The administrator API shares the public listener and relies on the `ADMIN` role checked by the
  services. A separate listener or host for it can be added later.
