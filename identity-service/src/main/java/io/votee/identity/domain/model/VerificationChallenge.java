package io.votee.identity.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A one-time code sent to {@code target} (a canonical email or an E.164 phone) for an account and a specific
 * {@link VerificationPurpose}. Only the hash of the code is stored. A challenge accepts at most a fixed number of
 * guesses, expires, and is used once; a newer challenge on the same account and purpose supersedes it.
 */
public record VerificationChallenge(UUID id, UUID accountId, VerificationPurpose purpose, VerificationChannel channel,
                                    String target, String codeHash, Instant expiresAt, Instant consumedAt) {
    public VerificationChallenge {
        Objects.requireNonNull(id);
        Objects.requireNonNull(accountId);
        Objects.requireNonNull(purpose);
        Objects.requireNonNull(channel);
        Objects.requireNonNull(target);
        Objects.requireNonNull(codeHash);
        Objects.requireNonNull(expiresAt);
    }

    public boolean consumed() {
        return consumedAt != null;
    }
}
