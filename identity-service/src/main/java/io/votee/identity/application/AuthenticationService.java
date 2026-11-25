package io.votee.identity.application;

import java.time.Instant;
import java.util.Optional;

import org.springframework.transaction.annotation.Transactional;

import io.votee.identity.application.port.Clock;
import io.votee.identity.application.port.OpaqueTokens;
import io.votee.identity.application.port.PasswordHasher;
import io.votee.identity.domain.exception.EmailNotVerifiedException;
import io.votee.identity.domain.exception.InvalidCredentialsException;
import io.votee.identity.domain.exception.InvalidRefreshTokenException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.Email;
import io.votee.identity.domain.repository.AccountRepository;
import io.votee.identity.domain.repository.RefreshTokenRepository;
import io.votee.platform.Uuid7;

/**
 * Login, refresh and logout. Refresh tokens are single-use: each refresh rotates the token within
 * its family, and presenting a spent token revokes the family, since only a leaked token can be
 * presented twice.
 */
public class AuthenticationService {
    private final AccountRepository accounts;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordHasher hasher;
    private final OpaqueTokens opaque;
    private final TokenIssuer tokens;
    private final LoginPolicy policy;
    private final Clock clock;

    public AuthenticationService(AccountRepository accounts, RefreshTokenRepository refreshTokens, PasswordHasher hasher,
                          OpaqueTokens opaque, TokenIssuer tokens, LoginPolicy policy, Clock clock) {
        this.accounts = accounts;
        this.refreshTokens = refreshTokens;
        this.hasher = hasher;
        this.opaque = opaque;
        this.tokens = tokens;
        this.policy = policy;
        this.clock = clock;
    }

    /**
     * An attempt is claimed before the password is checked, so parallel guesses cannot exceed the limit; a locked
     * account answers exactly like a wrong password. The claimed attempt and its reset must survive the
     * exceptions below, hence no rollback for them.
     */
    @Transactional(noRollbackFor = {InvalidCredentialsException.class, EmailNotVerifiedException.class})
    public TokenPair login(String email, String password) {
        Optional<Account> found = parse(email).flatMap(accounts::findByEmail);
        Instant now = clock.now();
        boolean claimed = found.isPresent()
                && accounts.claimLoginAttempt(found.get().id(), policy.maxAttempts(), now, now.plus(policy.lockDuration()));
        // Always spend the hashing time, so an unknown email or a locked account is indistinguishable from a wrong password.
        boolean ok = hasher.matches(password == null ? "" : password, found.map(Account::passwordHash).orElse(null));
        if (!ok || !claimed) {
            throw new InvalidCredentialsException("the email or password is wrong, or the account is temporarily locked");
        }
        Account account = found.get();
        accounts.clearLoginAttempts(account.id());
        if (!account.emailVerified()) throw new EmailNotVerifiedException("verify the email address before logging in");
        return tokens.forAccount(account, Uuid7.next());
    }

    /** The revocation of a replayed token must survive the exception, hence no rollback for it. */
    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public TokenPair refresh(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) throw new InvalidRefreshTokenException("refresh token is required");
        String hash = opaque.hash(refreshToken);
        Instant now = clock.now();
        var consumed = refreshTokens.consume(hash, now);
        if (consumed.isEmpty()) {
            refreshTokens.familyOf(hash).ifPresent(family -> refreshTokens.revokeFamily(family, now));
            throw new InvalidRefreshTokenException("the refresh token is not valid");
        }
        Account account = accounts.findById(consumed.get().accountId())
                .orElseThrow(() -> new InvalidRefreshTokenException("the refresh token is not valid"));
        return tokens.forAccount(account, consumed.get().familyId());
    }

    @Transactional
    public void logout(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) return;
        refreshTokens.familyOf(opaque.hash(refreshToken)).ifPresent(f -> refreshTokens.revokeFamily(f, clock.now()));
    }

    private static Optional<Email> parse(String email) {
        try {
            return Optional.of(new Email(email));
        } catch (io.votee.identity.domain.exception.InvalidInputException e) {
            return Optional.empty();
        }
    }
}
