package io.votee.identity.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Binding between an external OIDC subject ({@code (provider, providerSubject)}) and a Votee {@link Account}. */
public record ExternalIdentity(AuthProvider provider, String providerSubject, UUID accountId, String email,
                               Instant createdAt, Instant lastLoginAt) {
    public ExternalIdentity {
        Objects.requireNonNull(provider);
        Objects.requireNonNull(providerSubject);
        Objects.requireNonNull(accountId);
        Objects.requireNonNull(email);
        Objects.requireNonNull(createdAt);
        Objects.requireNonNull(lastLoginAt);
    }
}
