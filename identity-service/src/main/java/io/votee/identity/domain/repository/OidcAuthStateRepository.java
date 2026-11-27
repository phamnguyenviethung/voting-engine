package io.votee.identity.domain.repository;

import java.time.Instant;
import java.util.Optional;

import io.votee.identity.domain.model.AuthProvider;
import io.votee.identity.domain.model.OidcAuthState;

public interface OidcAuthStateRepository {
    void insert(OidcAuthState state, Instant now);

    /** Atomically marks an active state as consumed and returns it; empty if unknown, expired, or already used. */
    Optional<OidcAuthState> consume(String stateHash, AuthProvider provider, Instant now);

    int deleteExpiredBefore(Instant expiredBefore);
}
