package io.votee.identity.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.votee.identity.domain.model.AuthProvider;
import io.votee.identity.domain.model.ExternalIdentity;

public interface ExternalIdentityRepository {
    Optional<ExternalIdentity> find(AuthProvider provider, String providerSubject);

    List<AuthProvider> findProvidersByAccount(UUID accountId);

    /** Inserts the external identity binding; false if either (provider, subject) or (account, provider) already exists. */
    boolean insertIfAbsent(ExternalIdentity identity);

    void touchLastLogin(AuthProvider provider, String providerSubject, String email, Instant now);

    boolean deleteByAccountAndProvider(UUID accountId, AuthProvider provider);
}
