package io.votee.identity.application;

import java.time.Instant;
import java.util.Set;

import org.springframework.transaction.annotation.Transactional;

import io.votee.identity.application.port.Clock;
import io.votee.identity.application.port.MailSender;
import io.votee.identity.application.port.PasswordHasher;
import io.votee.identity.domain.exception.EmailDomainNotAllowedException;
import io.votee.identity.domain.exception.EmailTakenException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.Email;
import io.votee.identity.domain.model.IdentityLevel;
import io.votee.identity.domain.model.RawPassword;
import io.votee.identity.domain.model.Role;
import io.votee.identity.domain.model.VerificationPurpose;
import io.votee.identity.domain.repository.AccountRepository;
import io.votee.platform.Uuid7;

/**
 * Registers an account at level ACCOUNT with an unverified email and sends the verification code. The unique
 * index on the canonical email decides races, not a prior lookup.
 */
public class RegisterAccountService {
    private final AccountRepository accounts;
    private final PasswordHasher hasher;
    private final VerificationCodes codes;
    private final MailSender mail;
    private final RegistrationPolicy policy;
    private final Clock clock;

    public RegisterAccountService(AccountRepository accounts, PasswordHasher hasher, VerificationCodes codes, MailSender mail,
                                  RegistrationPolicy policy, Clock clock) {
        this.accounts = accounts;
        this.hasher = hasher;
        this.codes = codes;
        this.mail = mail;
        this.policy = policy;
        this.clock = clock;
    }

    @Transactional
    public Account register(String email, String password) {
        var address = new Email(email);
        if (policy.blocks(address.domain())) {
            throw new EmailDomainNotAllowedException("addresses on " + address.domain() + " cannot register");
        }
        var raw = new RawPassword(password);
        Instant now = clock.now();
        accounts.deleteUnverified(address, now.minus(policy.unverifiedAccountTtl()));
        Account account = Account.register(Uuid7.next(), address, hasher.hash(raw), now);
        if (!accounts.insertIfEmailFree(account, now)) {
            throw new EmailTakenException("an account with this email already exists");
        }
        String code = codes.issue(account, VerificationPurpose.EMAIL_VERIFICATION, address.canonical(), now);
        mail.sendVerificationCode(address, code, codes.validity());
        return account;
    }

    /**
     * Idempotent creation of an administrator at startup; an existing account is left unchanged. The address
     * comes from the operator's configuration, so it counts as verified.
     */
    @Transactional
    public Account ensureAdmin(String email, String password) {
        var address = new Email(email);
        var existing = accounts.findByEmail(address);
        if (existing.isPresent()) return existing.get();
        Instant now = clock.now();
        Account admin = Account.register(Uuid7.next(), address, hasher.hash(new RawPassword(password)), now)
                .withAccess(IdentityLevel.VERIFIED_ACCOUNT, Set.of(Role.ADMIN))
                .withEmailVerified(now);
        if (!accounts.insertIfEmailFree(admin, now)) return accounts.findByEmail(address).orElseThrow();
        return admin;
    }
}
