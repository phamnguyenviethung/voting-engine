package io.votee.identity.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Single-use server-side OIDC authorization state linking {@code state} (stored as SHA-256 hash), {@code nonce}
 * (ID Token replay defense), PKCE {@code code_verifier}, and the allowlisted {@code redirect_uri}.
 */
public record OidcAuthState(String stateHash, AuthProvider provider, String nonce, String codeVerifier,
                            String redirectUri, Instant expiresAt, Instant consumedAt) {
    public OidcAuthState {
        Objects.requireNonNull(stateHash);
        Objects.requireNonNull(provider);
        Objects.requireNonNull(nonce);
        Objects.requireNonNull(codeVerifier);
        Objects.requireNonNull(redirectUri);
        Objects.requireNonNull(expiresAt);
    }
}
