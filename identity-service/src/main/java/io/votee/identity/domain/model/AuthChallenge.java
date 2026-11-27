package io.votee.identity.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A short-lived single-use opaque challenge token (only its SHA-256 hash is stored) bridging multi-step
 * authentication flows: a verified password-reset session or a pending login Email OTP challenge.
 */
public record AuthChallenge(UUID id, String tokenHash, UUID accountId, Purpose purpose, AuthMethod authMethod,
                            Instant expiresAt, Instant consumedAt) {
    public enum Purpose { PASSWORD_RESET, LOGIN_OTP }

    public AuthChallenge {
        Objects.requireNonNull(id);
        Objects.requireNonNull(tokenHash);
        Objects.requireNonNull(accountId);
        Objects.requireNonNull(purpose);
        Objects.requireNonNull(expiresAt);
    }

    public boolean consumed() {
        return consumedAt != null;
    }
}
