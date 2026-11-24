package io.votee.identity.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import io.votee.identity.domain.model.SigningKey;

public interface SigningKeyRepository {
    Optional<SigningKey> findActive();

    /** Inserts a new ACTIVE key unless one exists (partial unique index); false if another instance won. */
    boolean insertActiveIfNone(SigningKey key);

    /** Atomically retires the active key (valid until {@code validUntil}) and inserts {@code next} as active. */
    void rotate(SigningKey next, Instant validUntil, Instant now);

    List<SigningKey> findPublishable(Instant now);
}
