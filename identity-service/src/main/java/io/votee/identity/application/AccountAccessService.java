package io.votee.identity.application;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

import io.votee.identity.application.port.Clock;
import io.votee.identity.domain.exception.AccountNotFoundException;
import io.votee.identity.domain.exception.InvalidInputException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.AuthProvider;
import io.votee.identity.domain.model.IdentityLevel;
import io.votee.identity.domain.model.Role;
import io.votee.identity.domain.repository.AccountRepository;
import io.votee.identity.domain.repository.ExternalIdentityRepository;

/**
 * Reads accounts and changes their access (verification level, roles). A change reaches existing
 * tokens only when they are refreshed, so it takes effect within one access-token lifetime.
 */
public class AccountAccessService {
    private final AccountRepository accounts;
    private final ExternalIdentityRepository externalIdentities;
    private final Clock clock;

    public AccountAccessService(AccountRepository accounts, ExternalIdentityRepository externalIdentities, Clock clock) {
        this.accounts = accounts;
        this.externalIdentities = externalIdentities;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Account get(UUID id) {
        return accounts.findById(id).orElseThrow(() -> new AccountNotFoundException("account " + id + " does not exist"));
    }

    @Transactional(readOnly = true)
    public List<AuthProvider> providersOf(UUID id) {
        return externalIdentities.findProvidersByAccount(id);
    }

    @Transactional
    public Account updateAccess(UUID id, IdentityLevel level, Set<Role> roles) {
        return updateAccess(id, level, roles, null);
    }

    @Transactional
    public Account updateAccess(UUID id, IdentityLevel level, Set<Role> roles, Boolean emailOtpRequired) {
        if (level == null) throw new InvalidInputException("identity_level must be ACCOUNT or VERIFIED_ACCOUNT");
        Account existing = get(id);
        Account updated = existing.withAccess(level, roles == null ? Set.of() : roles);
        if (emailOtpRequired != null) updated = updated.withEmailOtpRequired(emailOtpRequired);
        accounts.updateAccess(updated, clock.now());
        return updated;
    }
}
