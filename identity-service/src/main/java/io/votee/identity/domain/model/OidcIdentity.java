package io.votee.identity.domain.model;

import java.util.Objects;

/** Verified identity claims extracted from an external OIDC provider's signed ID Token. */
public record OidcIdentity(AuthProvider provider, String subject, Email email, boolean emailVerified) {
    public OidcIdentity {
        Objects.requireNonNull(provider);
        Objects.requireNonNull(subject);
        Objects.requireNonNull(email);
    }
}
