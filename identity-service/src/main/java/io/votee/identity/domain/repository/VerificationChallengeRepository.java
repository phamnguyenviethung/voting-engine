package io.votee.identity.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import io.votee.identity.domain.model.VerificationChallenge;
import io.votee.identity.domain.model.VerificationPurpose;

public interface VerificationChallengeRepository {
    void insert(VerificationChallenge challenge, Instant now);

    /** The newest challenge of the account for {@code purpose}; only this one can be answered. */
    Optional<VerificationChallenge> findLatest(UUID accountId, VerificationPurpose purpose);

    /** When the newest challenge of the account for {@code purpose} was sent. */
    Optional<Instant> lastSentAt(UUID accountId, VerificationPurpose purpose);

    /** How many challenges were issued for {@code (accountId, purpose)} at or after {@code since} (for backoff). */
    int countSentSince(UUID accountId, VerificationPurpose purpose, Instant since);

    /**
     * Counts one guess against an open, unexpired challenge that has guesses left; false otherwise. Claimed
     * before the code is compared, so parallel guesses cannot exceed the limit.
     */
    boolean claimAttempt(UUID id, int maxAttempts, Instant now);

    /** Marks the challenge used; false if it already was. */
    boolean consume(UUID id, Instant now);
}
