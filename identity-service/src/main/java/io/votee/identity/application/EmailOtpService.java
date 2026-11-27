package io.votee.identity.application;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

import io.votee.identity.application.port.Clock;
import io.votee.identity.application.port.MailSender;
import io.votee.identity.application.port.OpaqueTokens;
import io.votee.identity.domain.exception.AccountNotFoundException;
import io.votee.identity.domain.exception.EmailOtpRequiredException;
import io.votee.identity.domain.exception.InvalidAuthChallengeException;
import io.votee.identity.domain.exception.InvalidVerificationCodeException;
import io.votee.identity.domain.exception.VerificationRateLimitedException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.AuthChallenge;
import io.votee.identity.domain.model.AuthMethod;
import io.votee.identity.domain.model.VerificationPurpose;
import io.votee.identity.domain.repository.AccountRepository;
import io.votee.identity.domain.repository.AuthChallengeRepository;
import io.votee.platform.Uuid7;

/**
 * Manages Email OTP verification both for login-time MFA challenges (keyed by an unauthenticated single-use
 * {@code challenge_token}) and for authenticated step-up verification (keyed by the caller's access token),
 * as well as self-service toggling of the account's {@code email_otp_required} flag.
 */
public class EmailOtpService {
    public static final String EMAIL_OTP_AMR = "email_otp";
    private static final String INVALID_CHALLENGE = "the login challenge is invalid, expired, or already used";

    private final AccountRepository accounts;
    private final AuthChallengeRepository authChallenges;
    private final VerificationCodes codes;
    private final OpaqueTokens opaque;
    private final TokenIssuer tokens;
    private final MailSender mail;
    private final EmailOtpPolicy policy;
    private final Clock clock;

    public EmailOtpService(AccountRepository accounts, AuthChallengeRepository authChallenges, VerificationCodes codes,
                           OpaqueTokens opaque, TokenIssuer tokens, MailSender mail, EmailOtpPolicy policy, Clock clock) {
        this.accounts = accounts;
        this.authChallenges = authChallenges;
        this.codes = codes;
        this.opaque = opaque;
        this.tokens = tokens;
        this.mail = mail;
        this.policy = policy;
        this.clock = clock;
    }

    /** Creates and persists a pending login OTP challenge and returns the raw challenge token for the client. */
    public String startLoginChallenge(Account account, AuthMethod method, Instant now) {
        String raw = opaque.newChallengeToken();
        authChallenges.insert(new AuthChallenge(Uuid7.next(), opaque.hash(raw), account.id(),
                AuthChallenge.Purpose.LOGIN_OTP, method, now.plus(policy.challengeTtl()), null), now);
        return raw;
    }

    public EmailOtpPolicy policy() {
        return policy;
    }

    /** Sends (or resends) a 6-digit OTP to the account's email for a pending login challenge. */
    @Transactional
    public Duration requestForChallenge(String challengeToken) {
        Instant now = clock.now();
        AuthChallenge challenge = activeChallenge(challengeToken, now);
        Account account = lock(challenge.accountId());
        if (!authChallenges.claimSend(challenge.id(), codes.maxSendsPerChallenge(), now)) {
            Duration remaining = Duration.between(now, challenge.expiresAt());
            throw new VerificationRateLimitedException(
                    "too many codes were requested for this sign-in challenge; sign in again",
                    remaining.isPositive() ? remaining : Duration.ofSeconds(60));
        }
        String code = codes.issue(account, VerificationPurpose.EMAIL_OTP, account.email().canonical(), now);
        mail.sendLoginOtpCode(account.email(), code, codes.validity());
        return codes.validity();
    }

    /** Verifies the OTP for a pending login challenge, consumes the challenge once, and issues tokens. */
    @Transactional(noRollbackFor = InvalidVerificationCodeException.class)
    public TokenPair verifyForChallenge(String challengeToken, String code) {
        Instant now = clock.now();
        AuthChallenge challenge = activeChallenge(challengeToken, now);
        Account account = lock(challenge.accountId());
        codes.check(account.id(), VerificationPurpose.EMAIL_OTP, code, now);
        if (!authChallenges.consume(challenge.id(), now)) {
            throw new InvalidAuthChallengeException(INVALID_CHALLENGE);
        }
        List<String> amr = challenge.authMethod() == null
                ? List.of(EMAIL_OTP_AMR)
                : List.of(challenge.authMethod().amr(), EMAIL_OTP_AMR);
        return tokens.forAccount(account, Uuid7.next(), amr, now);
    }

    /** Sends a step-up OTP to the authenticated caller's email. */
    @Transactional
    public Duration requestStepUp(UUID accountId) {
        Instant now = clock.now();
        Account account = lock(accountId);
        String code = codes.issue(account, VerificationPurpose.EMAIL_OTP, account.email().canonical(), now);
        mail.sendLoginOtpCode(account.email(), code, codes.validity());
        return codes.validity();
    }

    /** Verifies a step-up OTP and issues a fresh token pair recording {@code email_otp} and {@code otp_verified_at}. */
    @Transactional(noRollbackFor = InvalidVerificationCodeException.class)
    public TokenPair verifyStepUp(UUID accountId, String code, List<String> existingAmr) {
        Instant now = clock.now();
        Account account = lock(accountId);
        codes.check(account.id(), VerificationPurpose.EMAIL_OTP, code, now);
        List<String> amr = new ArrayList<>();
        if (existingAmr != null) {
            for (String m : existingAmr) {
                if (m != null && !m.isBlank() && !amr.contains(m)) amr.add(m);
            }
        }
        if (!amr.contains(EMAIL_OTP_AMR)) amr.add(EMAIL_OTP_AMR);
        return tokens.forAccount(account, Uuid7.next(), List.copyOf(amr), now);
    }

    /**
     * Enables or disables login-time Email OTP for the authenticated account. Disabling requires a fresh step-up
     * Email OTP verification so a stolen access token cannot silently downgrade account security.
     */
    @Transactional
    public Account setRequired(UUID accountId, boolean enabled, Instant callerOtpVerifiedAt) {
        Instant now = clock.now();
        Account account = lock(accountId);
        if (!enabled && account.emailOtpRequired()) {
            policy.requireStepUp(account, callerOtpVerifiedAt, now);
        }
        if (account.emailOtpRequired() == enabled) return account;
        Account updated = account.withEmailOtpRequired(enabled);
        accounts.updateEmailOtpRequired(account.id(), enabled, now);
        return updated;
    }

    private AuthChallenge activeChallenge(String challengeToken, Instant now) {
        if (challengeToken == null || challengeToken.isBlank()) {
            throw new InvalidAuthChallengeException(INVALID_CHALLENGE);
        }
        return authChallenges.findActive(opaque.hash(challengeToken.trim()), AuthChallenge.Purpose.LOGIN_OTP, now)
                .orElseThrow(() -> new InvalidAuthChallengeException(INVALID_CHALLENGE));
    }

    private Account lock(UUID accountId) {
        return accounts.lockById(accountId)
                .orElseThrow(() -> new AccountNotFoundException("account " + accountId + " does not exist"));
    }
}
