package io.votee.identity.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import io.votee.identity.domain.model.AuthChallenge;

public interface AuthChallengeRepository {
    void insert(AuthChallenge challenge, Instant now);

    /** Returns an active (unconsumed, unexpired) challenge for the token hash and purpose. */
    Optional<AuthChallenge> findActive(String tokenHash, AuthChallenge.Purpose purpose, Instant now);

    /**
     * Atomically marks an active challenge as consumed (one statement), preventing parallel replays.
     * Empty if unknown, expired, wrong purpose, or already consumed.
     */
    Optional<AuthChallenge> consumeByTokenHash(String tokenHash, AuthChallenge.Purpose purpose, Instant now);

    /** Atomically consumes an active challenge by id; false if already consumed or expired. */
    boolean consume(UUID id, Instant now);

    /**
     * Atomically claims one OTP send slot against an active challenge up to {@code maxSends}; false if the
     * challenge is expired, consumed, or has already exhausted its send allowance.
     */
    boolean claimSend(UUID id, int maxSends, Instant now);

    /** Invalidates every open challenge of the account for {@code purpose}. */
    void revokeAllForAccount(UUID accountId, AuthChallenge.Purpose purpose, Instant now);

    /** Removes challenges that expired before {@code expiredBefore}. */
    int deleteExpiredBefore(Instant expiredBefore);
}
