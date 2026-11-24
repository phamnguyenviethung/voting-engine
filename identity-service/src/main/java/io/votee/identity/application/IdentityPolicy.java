package io.votee.identity.application;

import java.time.Duration;

/**
 * Token lifetimes. The access-token TTL bounds how long a revoked or demoted identity keeps working,
 * so it is deliberately short; the value is an open question (ADR-0010) and is configurable.
 */
public record IdentityPolicy(Duration accessTokenTtl, Duration refreshTokenTtl, Duration keyOverlap) {
}
