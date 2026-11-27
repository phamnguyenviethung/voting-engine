package io.votee.identity.application;

import java.time.Instant;
import java.util.Optional;

import org.springframework.transaction.annotation.Transactional;

import io.votee.identity.application.port.Clock;
import io.votee.identity.application.port.MailSender;
import io.votee.identity.domain.exception.InvalidInputException;
import io.votee.identity.domain.exception.InvalidVerificationCodeException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.Email;
import io.votee.identity.domain.model.VerificationPurpose;
import io.votee.identity.domain.repository.AccountRepository;

/**
 * Proves that the owner of an account reads its mailbox. Both operations run before the owner can log in, so
 * they are addressed by email; neither tells the caller whether an account exists for it.
 */
public class EmailVerificationService {
    private final AccountRepository accounts;
    private final VerificationCodes codes;
    private final MailSender mail;
    private final Clock clock;

    public EmailVerificationService(AccountRepository accounts, VerificationCodes codes, MailSender mail, Clock clock) {
        this.accounts = accounts;
        this.codes = codes;
        this.mail = mail;
        this.clock = clock;
    }

    /**
     * Sends a new code if an unverified account exists for the mailbox. Throws when a send limit is reached; the
     * web layer answers the same in every case so the endpoint does not reveal accounts.
     */
    @Transactional
    public void resend(String email) {
        Optional<Email> address = parse(email);
        Optional<Account> found = address.flatMap(accounts::findByEmail).flatMap(a -> accounts.lockById(a.id()));
        if (found.isEmpty() || found.get().emailVerified()) return;
        Account account = found.get();
        String code = codes.issue(account, VerificationPurpose.EMAIL_VERIFICATION, account.email().canonical(), clock.now());
        mail.sendVerificationCode(account.email(), code, codes.validity());
    }

    /** A wrong guess still counts against the challenge, hence no rollback for it. */
    @Transactional(noRollbackFor = InvalidVerificationCodeException.class)
    public void verify(String email, String code) {
        Account account = parse(email).flatMap(accounts::findByEmail)
                .orElseThrow(() -> new InvalidVerificationCodeException("the code is wrong or no longer valid; request a new one"));
        Instant now = clock.now();
        codes.check(account.id(), VerificationPurpose.EMAIL_VERIFICATION, code, now);
        accounts.markEmailVerified(account.id(), now);
    }

    private static Optional<Email> parse(String email) {
        try {
            return Optional.of(new Email(email));
        } catch (InvalidInputException e) {
            return Optional.empty();
        }
    }
}
