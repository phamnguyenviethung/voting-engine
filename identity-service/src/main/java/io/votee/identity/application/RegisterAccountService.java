package io.votee.identity.application;

import java.time.Instant;

import org.springframework.transaction.annotation.Transactional;

import io.votee.identity.application.port.Clock;
import io.votee.identity.application.port.PasswordHasher;
import io.votee.identity.domain.exception.EmailTakenException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.Email;
import io.votee.identity.domain.model.RawPassword;
import io.votee.identity.domain.repository.AccountRepository;
import io.votee.platform.Uuid7;

/** Registers an account at level ACCOUNT. The unique email index decides races, not a prior lookup. */
public class RegisterAccountService {
    private final AccountRepository accounts;
    private final PasswordHasher hasher;
    private final Clock clock;

    public RegisterAccountService(AccountRepository accounts, PasswordHasher hasher, Clock clock) {
        this.accounts = accounts;
        this.hasher = hasher;
        this.clock = clock;
    }

    @Transactional
    public Account register(String email, String password) {
        var address = new Email(email);
        var raw = new RawPassword(password);
        Account account = Account.register(Uuid7.next(), address, hasher.hash(raw));
        Instant now = clock.now();
        if (!accounts.insertIfEmailFree(account, now)) {
            throw new EmailTakenException("an account with this email already exists");
        }
        return account;
    }

    /** Idempotent creation of an administrator at startup; an existing account is left unchanged. */
    @Transactional
    public Account ensureAdmin(String email, String password) {
        var address = new Email(email);
        var existing = accounts.findByEmail(address);
        if (existing.isPresent()) return existing.get();
        Account admin = Account.register(Uuid7.next(), address, hasher.hash(new RawPassword(password)))
                .withAccess(io.votee.identity.domain.model.IdentityLevel.VERIFIED_ACCOUNT,
                        java.util.Set.of(io.votee.identity.domain.model.Role.ADMIN));
        if (!accounts.insertIfEmailFree(admin, clock.now())) return accounts.findByEmail(address).orElseThrow();
        return admin;
    }
}
