# ADR-0018: ASN lookup and proof of work for risky vote requests

- Status: Accepted. Implemented in voting-api, the integrity detectors and the gateway (2026-11-25)
- Date: 2026-11-25

## Context
Vote farms rent servers and proxies, and some of them send many votes through one network. ADR-0015 limits each
client at the gateway, and ADR-0017 reviews votes after the fact. Neither makes a vote from a rented server cost more
than a vote from a phone. Captchas from third parties (reCAPTCHA, Turnstile) need an external service and a frontend,
and scripts defeat them. Blocking hosting networks outright would also block people on a VPN.

## Decision
- **Offline ASN lookup.** voting-api loads an ip2asn TSV file (iptoasn.com, public domain) from `VOTEE_ASN_DB` into a
  sorted range table and answers lookups with a binary search, without calling anyone. `make asn-download` fetches
  the file into `deploy/asn/`, which the stack mounts.
  - A classifier marks hosting providers by ASN number or by a keyword in the AS description: the largest clouds and
    hosts by default, extended per deployment.
  - The ASN and the hosting flag join the vote's signals (`voting.VoteSignalsRecorded.v1` gains the optional `asn`
    and `hosting_network`).
  - A fifth detector, `HOSTING_NETWORK`, opens a case when at least 3 actors voted from one hosting ASN.
- **Self-hosted proof of work**, asked only where risk is higher:
  - when the vote comes from a hosting network;
  - when the client's network (the same keyed /24 or /64 as the signals) sent more than
    `VOTEE_POW_NETWORK_VOTES_PER_MIN` votes this minute. This uses a Redis counter and fails open.

  Everyone else votes without it, so carrier NAT and offices are slowed down when busy, never blocked.

  How it works:
  - `GET /v1/pow/challenge` returns a stateless challenge: 16 random bytes, an expiry and the difficulty, signed with
    an HMAC (`VOTEE_POW_SECRET`).
  - The client finds a nonce such that `sha256(challenge ":" nonce)` has `difficulty` leading zero bits (default 18),
    and sends `X-Pow-Challenge` and `X-Pow-Nonce` with the vote.
  - Each challenge works once: Redis `SET NX` until it expires. Without Redis it can be reused until expiry
    (fail open, like the rate limiter).
  - A request that needs a proof and lacks a valid one gets `428 POW_REQUIRED` with a fresh challenge. The check runs
    before the vote transaction and is never stored under the idempotency key.
  - Metric: `votee_pow_requests_total{reason, outcome}`.

## Alternatives considered
- **Block hosting ASNs:** cheap, but blocks VPN users and only moves farms to residential proxies.
- **Third-party captcha:** an external dependency and a frontend. Scripts and captcha farms solve them, as the 2009
  Time 100 poll showed (ADR-0010).
- **Proof of work on every vote:** it would slow every phone at the busiest moment, for an attacker who has servers
  anyway.
- **Proof of work for guest issuance in identity-service:** the vote is the scarce action, and gating it covers
  guests too. A second implementation in Java, with its own replay store, would add little on top of the gateway's
  per-client guest bucket (ADR-0015).
- **An online ASN or reputation API per vote:** latency and a dependency on the hot path.
- **JA3/JA4 TLS fingerprints:** TLS ends at the gateway, Chrome randomizes extension order, and `curl-impersonate`
  copies browsers.

## Consequences
- Two secrets (`VOTEE_POW_SECRET`, `VOTEE_SIGNALS_KEY`) and an optional data file that needs refreshing. ASN
  ownership changes, and a stale file misclassifies networks.
- Proof of work raises the cost of a flood. It does not stop a funded attacker; fraud review remains the backstop.
- Clients must handle `428` and solve challenges (WebCrypto in browsers). The CORS headers allow `X-Pow-*`.
