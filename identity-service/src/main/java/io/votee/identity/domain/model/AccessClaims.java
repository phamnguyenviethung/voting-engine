package io.votee.identity.domain.model;

import java.time.Instant;
import java.util.Set;

/**
 * What an access token asserts. {@code actorType} is ACCOUNT or GUEST. {@code accountCreatedAt} is when the account
 * registered (null for a guest); campaigns that require a minimum account age check it without calling identity.
 */
public record AccessClaims(String subject, String actorType, IdentityLevel level, Set<Role> roles, Instant issuedAt,
                           Instant expiresAt, Instant accountCreatedAt) {
}
