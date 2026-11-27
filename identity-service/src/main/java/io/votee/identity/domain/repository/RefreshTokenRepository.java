package io.votee.identity.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import io.votee.identity.domain.model.RefreshToken;

public interface RefreshTokenRepository {
    void insert(RefreshToken token, Instant now);

    /**
     * Atomically marks a live token as used (one statement), so two concurrent refreshes with the
     * same token cannot both succeed. Empty if the token is unknown, expired, used or revoked.
     */
    Optional<RefreshToken> consume(String tokenHash, Instant now);

    /** The family of a token that exists, whatever its state. */
    Optional<UUID> familyOf(String tokenHash);

    /** Revokes every token of the family. */
    void revokeFamily(UUID familyId, Instant now);

    /** Revokes every active refresh token of the account across all sessions/devices. */
    void revokeAllByAccount(UUID accountId, Instant now);
}
