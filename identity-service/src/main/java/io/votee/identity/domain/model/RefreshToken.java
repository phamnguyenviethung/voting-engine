package io.votee.identity.domain.model;

import java.time.Instant;
import java.util.UUID;

/**
 * The stored form of a refresh token: only its hash. Tokens belong to a family (one login); using a
 * token twice means it leaked, so the whole family is revoked.
 */
public record RefreshToken(String tokenHash, UUID familyId, UUID accountId, Instant expiresAt) {
}
