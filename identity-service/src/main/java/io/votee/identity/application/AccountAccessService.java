package io.votee.identity.application;

import java.util.Set;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

import io.votee.identity.application.port.Clock;
import io.votee.identity.domain.exception.AccountNotFoundException;
import io.votee.identity.domain.exception.InvalidInputException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.IdentityLevel;
import io.votee.identity.domain.model.Role;
import io.votee.identity.domain.repository.AccountRepository;

/**
 * Reads accounts and changes their access (verification level, roles). A change reaches existing
 * tokens only when they are refreshed, so it takes effect within one access-token lifetime.
 */
public class AccountAccessService {
    private final AccountRepository accounts;
    private final Clock clock;

    public AccountAccessService(AccountRepository accounts, Clock clock) {
        this.accounts = accounts;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Account get(UUID id) {
        return accounts.findById(id).orElseThrow(() -> new AccountNotFoundException("account " + id + " does not exist"));
    }

    @Transactional
    public Account updateAccess(UUID id, IdentityLevel level, Set<Role> roles) {
        if (level == null || level == IdentityLevel.GUEST) throw new InvalidInputException("identity_level must be ACCOUNT or VERIFIED_ACCOUNT");
        Account updated = get(id).withAccess(level, roles == null ? Set.of() : roles);
        accounts.updateAccess(updated, clock.now());
        return updated;
    }
}
