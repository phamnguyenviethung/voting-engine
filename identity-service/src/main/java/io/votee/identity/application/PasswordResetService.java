package io.votee.identity.application;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

import io.votee.identity.application.port.Clock;
import io.votee.identity.application.port.MailSender;
import io.votee.identity.application.port.OpaqueTokens;
import io.votee.identity.application.port.PasswordHasher;
import io.votee.identity.domain.exception.AccountNotFoundException;
import io.votee.identity.domain.exception.InvalidAuthChallengeException;
import io.votee.identity.domain.exception.InvalidCredentialsException;
import io.votee.identity.domain.exception.InvalidInputException;
import io.votee.identity.domain.exception.InvalidVerificationCodeException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.AuthChallenge;
import io.votee.identity.domain.model.Email;
import io.votee.identity.domain.model.RawPassword;
import io.votee.identity.domain.model.VerificationPurpose;
import io.votee.identity.domain.repository.AccountRepository;
import io.votee.identity.domain.repository.AuthChallengeRepository;
import io.votee.identity.domain.repository.RefreshTokenRepository;
import io.votee.platform.Uuid7;

/**
 * Three-step password reset flow:
 * <ol>
 *   <li>{@link #request(String)} mails a 6-digit OTP if a verified account exists (caller always answers 202 so
 *       accounts cannot be enumerated).</li>
 *   <li>{@link #verify(String, String)} verifies and immediately consumes the OTP, returning a single-use
 *       256-bit {@code reset_token} so the UI can validate the code before asking for a new password.</li>
 *   <li>{@link #confirm(String, String)} validates the new password first (preserving the reset token on weak
 *       password input), atomically consumes the reset token, updates the hash, clears any login lockout, revokes
 *       all active refresh tokens and open login challenges, and mails a security notice.</li>
 * </ol>
 */
public class PasswordResetService {
    private static final String WRONG_CODE = "the code is wrong or no longer valid; request a new one";
    private static final String INVALID_TOKEN = "the reset token is invalid, expired, or already used";

    private final AccountRepository accounts;
    private final VerificationCodes codes;
    private final AuthChallengeRepository authChallenges;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordHasher hasher;
    private final OpaqueTokens opaque;
    private final MailSender mail;
    private final Duration resetTokenTtl;
    private final EmailOtpPolicy emailOtpPolicy;
    private final Clock clock;

    public PasswordResetService(AccountRepository accounts, VerificationCodes codes,
                                AuthChallengeRepository authChallenges, RefreshTokenRepository refreshTokens,
                                PasswordHasher hasher, OpaqueTokens opaque, MailSender mail,
                                Duration resetTokenTtl, EmailOtpPolicy emailOtpPolicy, Clock clock) {
        this.accounts = accounts;
        this.codes = codes;
        this.authChallenges = authChallenges;
        this.refreshTokens = refreshTokens;
        this.hasher = hasher;
        this.opaque = opaque;
        this.mail = mail;
        this.resetTokenTtl = resetTokenTtl;
        this.emailOtpPolicy = emailOtpPolicy;
        this.clock = clock;
    }

    /**
     * Mails a password-reset OTP if a verified account exists for the mailbox. Throws on send rate limits;
     * the web layer suppresses rate-limit errors and answers 202 in every case to prevent account enumeration.
     */
    @Transactional
    public void request(String email) {
        Optional<Account> found = parse(email).flatMap(accounts::findByEmail).flatMap(a -> accounts.lockById(a.id()));
        if (found.isEmpty() || !found.get().emailVerified()) return;
        Account account = found.get();
        String code = codes.issue(account, VerificationPurpose.PASSWORD_RESET, account.email().canonical(), clock.now());
        mail.sendPasswordResetCode(account.email(), code, codes.validity());
    }

    /** Verifies the OTP and mints a single-use reset token. Wrong guesses persist via noRollbackFor. */
    @Transactional(noRollbackFor = InvalidVerificationCodeException.class)
    public PasswordResetToken verify(String email, String code) {
        Account account = parse(email).flatMap(accounts::findByEmail).flatMap(a -> accounts.lockById(a.id()))
                .filter(Account::emailVerified)
                .orElseThrow(() -> new InvalidVerificationCodeException(WRONG_CODE));
        Instant now = clock.now();
        codes.check(account.id(), VerificationPurpose.PASSWORD_RESET, code, now);
        authChallenges.revokeAllForAccount(account.id(), AuthChallenge.Purpose.PASSWORD_RESET, now);
        String rawToken = opaque.newResetToken();
        authChallenges.insert(new AuthChallenge(Uuid7.next(), opaque.hash(rawToken), account.id(),
                AuthChallenge.Purpose.PASSWORD_RESET, null, now.plus(resetTokenTtl), null), now);
        return new PasswordResetToken(rawToken, resetTokenTtl);
    }

    /** Sets the new password, clears login lockouts, and revokes every active session of the account. */
    @Transactional
    public void confirm(String resetToken, String newPassword) {
        RawPassword raw = new RawPassword(newPassword);
        if (resetToken == null || resetToken.isBlank()) {
            throw new InvalidAuthChallengeException(INVALID_TOKEN);
        }
        Instant now = clock.now();
        AuthChallenge challenge = authChallenges
                .consumeByTokenHash(opaque.hash(resetToken.trim()), AuthChallenge.Purpose.PASSWORD_RESET, now)
                .orElseThrow(() -> new InvalidAuthChallengeException(INVALID_TOKEN));
        Account account = accounts.lockById(challenge.accountId())
                .orElseThrow(() -> new InvalidAuthChallengeException(INVALID_TOKEN));
        applyNewPassword(account, raw, now);
    }

    /**
     * Changes (or sets, for passwordless OIDC accounts) the password of an authenticated caller.
     * Passworded accounts verify {@code currentPassword} (plus step-up Email OTP if {@code email_otp_required} is
     * enabled) and reject reusing the current password; passwordless accounts require a fresh step-up Email OTP.
     */
    @Transactional
    public void changePassword(UUID accountId, String currentPassword, String newPassword, Instant callerOtpVerifiedAt) {
        RawPassword raw = new RawPassword(newPassword);
        Instant now = clock.now();
        Account account = accounts.lockById(accountId)
                .orElseThrow(() -> new AccountNotFoundException("account " + accountId + " does not exist"));
        if (account.hasPassword()) {
            if (currentPassword == null || !hasher.matches(currentPassword, account.passwordHash())) {
                throw new InvalidCredentialsException("current password is incorrect");
            }
            if (account.emailOtpRequired()) {
                emailOtpPolicy.requireStepUp(account, callerOtpVerifiedAt, now);
            }
            if (hasher.matches(raw.value(), account.passwordHash())) {
                throw new InvalidInputException("new password must differ from current password");
            }
        } else {
            emailOtpPolicy.requireStepUp(account, callerOtpVerifiedAt, now);
        }
        applyNewPassword(account, raw, now);
    }

    private void applyNewPassword(Account account, RawPassword raw, Instant now) {
        accounts.updatePassword(account.id(), hasher.hash(raw), now);
        refreshTokens.revokeAllByAccount(account.id(), now);
        authChallenges.revokeAllForAccount(account.id(), AuthChallenge.Purpose.PASSWORD_RESET, now);
        authChallenges.revokeAllForAccount(account.id(), AuthChallenge.Purpose.LOGIN_OTP, now);
        mail.sendPasswordChangedNotice(account.email());
    }

    private static Optional<Email> parse(String email) {
        try {
            return Optional.of(new Email(email));
        } catch (InvalidInputException e) {
            return Optional.empty();
        }
    }
}
