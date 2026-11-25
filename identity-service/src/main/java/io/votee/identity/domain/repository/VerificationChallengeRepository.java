package io.votee.identity.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import io.votee.identity.domain.model.VerificationChallenge;
import io.votee.identity.domain.model.VerificationChannel;

public interface VerificationChallengeRepository {
    void insert(VerificationChallenge challenge, Instant now);

    /** The newest challenge of the account on the channel; only this one can be answered. */
    Optional<VerificationChallenge> findLatest(UUID accountId, VerificationChannel channel);

    /** When the newest challenge of the account on the channel was sent. */
    Optional<Instant> lastSentAt(UUID accountId, VerificationChannel channel);

    /**
     * Counts one guess against an open, unexpired challenge that has guesses left; false otherwise. Claimed
     * before the code is compared, so parallel guesses cannot exceed the limit.
     */
    boolean claimAttempt(UUID id, int maxAttempts, Instant now);

    /** Marks the challenge used; false if it already was. */
    boolean consume(UUID id, Instant now);
}
