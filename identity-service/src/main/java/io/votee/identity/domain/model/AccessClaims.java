package io.votee.identity.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * What an access token asserts. {@code actorType} is ACCOUNT. {@code accountCreatedAt} is when the account
 * registered; campaigns that require a minimum account age check it without calling identity. {@code authMethods}
 * (JWT {@code amr}) and {@code otpVerifiedAt} allow step-up checks without calling identity per request.
 */
public record AccessClaims(String subject, String actorType, IdentityLevel level, Set<Role> roles, Instant issuedAt,
                           Instant expiresAt, Instant accountCreatedAt, List<String> authMethods,
                           Instant otpVerifiedAt) {
    public AccessClaims {
        authMethods = authMethods == null ? List.of() : List.copyOf(authMethods);
    }
}
