package io.votee.identity.application;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

import io.votee.identity.application.port.Clock;
import io.votee.identity.domain.exception.AccountLinkRequiredException;
import io.votee.identity.domain.exception.AccountNotFoundException;
import io.votee.identity.domain.exception.CannotUnlinkLastAuthMethodException;
import io.votee.identity.domain.exception.EmailDomainNotAllowedException;
import io.votee.identity.domain.exception.EmailOtpRequiredException;
import io.votee.identity.domain.exception.OidcAuthenticationException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.AuthMethod;
import io.votee.identity.domain.model.AuthProvider;
import io.votee.identity.domain.model.ExternalIdentity;
import io.votee.identity.domain.model.OidcIdentity;
import io.votee.identity.domain.repository.AccountRepository;
import io.votee.identity.domain.repository.ExternalIdentityRepository;
import io.votee.platform.Uuid7;

/**
 * Resolves, creates, or links a Votee {@link Account} after an external OIDC ID Token has been verified.
 * Kept separate from {@link GoogleOidcService} so external HTTP calls to Google never hold a PostgreSQL transaction.
 */
public class OidcAccountService {
    private final AccountRepository accounts;
    private final ExternalIdentityRepository externalIdentities;
    private final RegistrationPolicy registrationPolicy;
    private final EmailOtpService emailOtp;
    private final TokenIssuer tokens;
    private final Clock clock;

    public OidcAccountService(AccountRepository accounts, ExternalIdentityRepository externalIdentities,
                              RegistrationPolicy registrationPolicy, EmailOtpService emailOtp,
                              TokenIssuer tokens, Clock clock) {
        this.accounts = accounts;
        this.externalIdentities = externalIdentities;
        this.registrationPolicy = registrationPolicy;
        this.emailOtp = emailOtp;
        this.tokens = tokens;
        this.clock = clock;
    }

    @Transactional(noRollbackFor = EmailOtpRequiredException.class)
    public TokenPair completeLogin(OidcIdentity oidc) {
        if (!oidc.emailVerified()) {
            throw new OidcAuthenticationException("the identity provider did not verify this email address");
        }
        Instant now = clock.now();
        Account account = resolveAccount(oidc, now);
        if (emailOtp.policy().isRequired(account, 0)) {
            String challengeToken = emailOtp.startLoginChallenge(account, AuthMethod.GOOGLE_OIDC, now);
            throw EmailOtpRequiredException.forLogin(challengeToken, account.email().masked(), emailOtp.policy().challengeTtl());
        }
        return tokens.forAccount(account, Uuid7.next(), List.of(AuthMethod.GOOGLE_OIDC.amr()), null);
    }

    /** Verifies recent step-up OTP before spending single-use OIDC state or calling the external provider. */
    @Transactional(readOnly = true)
    public void requireStepUp(UUID accountId, Instant callerOtpVerifiedAt) {
        Account account = accounts.findById(accountId)
                .orElseThrow(() -> new AccountNotFoundException("account " + accountId + " does not exist"));
        emailOtp.policy().requireStepUp(account, callerOtpVerifiedAt, clock.now());
    }

    /** Manually links a verified OIDC identity to an authenticated caller's account (including privileged accounts). */
    @Transactional
    public Account linkToExistingAccount(UUID accountId, OidcIdentity oidc, Instant callerOtpVerifiedAt) {
        if (!oidc.emailVerified()) {
            throw new OidcAuthenticationException("the identity provider did not verify this email address");
        }
        Instant now = clock.now();
        Account account = accounts.lockById(accountId)
                .orElseThrow(() -> new AccountNotFoundException("account " + accountId + " does not exist"));
        emailOtp.policy().requireStepUp(account, callerOtpVerifiedAt, now);

        Optional<ExternalIdentity> existingLink = externalIdentities.find(oidc.provider(), oidc.subject());
        if (existingLink.isPresent()) {
            if (existingLink.get().accountId().equals(account.id())) {
                externalIdentities.touchLastLogin(oidc.provider(), oidc.subject(), oidc.email().value(), now);
                return account;
            }
            throw new AccountLinkRequiredException("this Google identity is already linked to another account");
        }
        return bindIdentity(oidc, account, now);
    }

    /** Unlinks an external OIDC provider from an authenticated account while preventing total lockout. */
    @Transactional
    public Account unlinkProvider(UUID accountId, AuthProvider provider, Instant callerOtpVerifiedAt) {
        Instant now = clock.now();
        Account account = accounts.lockById(accountId)
                .orElseThrow(() -> new AccountNotFoundException("account " + accountId + " does not exist"));
        emailOtp.policy().requireStepUp(account, callerOtpVerifiedAt, now);
        if (!account.hasPassword()) {
            boolean anotherProviderRemains = externalIdentities.findProvidersByAccount(account.id()).stream()
                    .anyMatch(p -> p != provider);
            if (!anotherProviderRemains) {
                throw new CannotUnlinkLastAuthMethodException(
                        "set a password before unlinking your last sign-in provider");
            }
        }
        externalIdentities.deleteByAccountAndProvider(account.id(), provider);
        return account;
    }

    private Account resolveAccount(OidcIdentity oidc, Instant now) {
        Optional<ExternalIdentity> existingLink = externalIdentities.find(oidc.provider(), oidc.subject());
        if (existingLink.isPresent()) {
            externalIdentities.touchLastLogin(oidc.provider(), oidc.subject(), oidc.email().value(), now);
            return accounts.findById(existingLink.get().accountId())
                    .orElseThrow(() -> new OidcAuthenticationException("linked account no longer exists"));
        }

        if (registrationPolicy.blocks(oidc.email().domain())) {
            throw new EmailDomainNotAllowedException("addresses on " + oidc.email().domain() + " cannot register");
        }

        Optional<Account> byEmail = accounts.findByEmail(oidc.email());
        if (byEmail.isEmpty()) {
            Account created = Account.registerOidc(Uuid7.next(), oidc.email(), now);
            if (accounts.insertIfEmailFree(created, now)) {
                return bindIdentity(oidc, created, now);
            }
            // Concurrent creation on the same canonical email; re-read and converge cleanly.
            byEmail = accounts.findByEmail(oidc.email());
            if (byEmail.isEmpty()) {
                throw new OidcAuthenticationException("could not complete sign-in; retry");
            }
        }

        Account existing = accounts.lockById(byEmail.get().id()).orElse(null);
        if (existing == null) {
            Account created = Account.registerOidc(Uuid7.next(), oidc.email(), now);
            if (!accounts.insertIfEmailFree(created, now)) {
                throw new OidcAuthenticationException("could not complete sign-in; retry");
            }
            return bindIdentity(oidc, created, now);
        }

        // Pre-Account Takeover defense: an unverified account has never logged in, voted, or paid, and may hold a
        // squatter's password. Delete it atomically and create a clean passwordless account for the verified owner.
        if (!existing.emailVerified() && accounts.deleteUnverifiedById(existing.id())) {
            Account clean = Account.registerOidc(Uuid7.next(), oidc.email(), now);
            if (!accounts.insertIfEmailFree(clean, now)) {
                throw new OidcAuthenticationException("could not complete sign-in; retry");
            }
            return bindIdentity(oidc, clean, now);
        }

        // Never silently auto-link privileged accounts (ADMIN / AUDITOR) via an external IdP.
        if (existing.isPrivileged()) {
            throw new AccountLinkRequiredException("privileged accounts cannot be auto-linked through an external provider");
        }
        return bindIdentity(oidc, existing, now);
    }

    private Account bindIdentity(OidcIdentity oidc, Account account, Instant now) {
        ExternalIdentity binding = new ExternalIdentity(oidc.provider(), oidc.subject(), account.id(),
                oidc.email().value(), now, now);
        if (externalIdentities.insertIfAbsent(binding)) {
            return account;
        }
        Optional<ExternalIdentity> concurrent = externalIdentities.find(oidc.provider(), oidc.subject());
        if (concurrent.isPresent() && concurrent.get().accountId().equals(account.id())) {
            externalIdentities.touchLastLogin(oidc.provider(), oidc.subject(), oidc.email().value(), now);
            return account;
        }
        throw new AccountLinkRequiredException("this account is already linked to a different external identity");
    }
}
