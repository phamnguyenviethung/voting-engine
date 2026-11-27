package io.votee.identity.domain.model;

import java.time.Instant;
import java.util.Set;

/**
 * What an access token asserts. {@code actorType} is ACCOUNT. {@code accountCreatedAt} is when the account
 * registered; campaigns that require a minimum account age check it without calling identity.
 */
public record AccessClaims(String subject, String actorType, IdentityLevel level, Set<Role> roles, Instant issuedAt,
                           Instant expiresAt, Instant accountCreatedAt) {
}
