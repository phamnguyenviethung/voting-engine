package io.votee.identity.infrastructure.config;

import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.votee.identity.application.AccountAccessService;
import io.votee.identity.application.AuthenticationService;
import io.votee.identity.application.EmailOtpPolicy;
import io.votee.identity.application.EmailOtpService;
import io.votee.identity.application.EmailVerificationService;
import io.votee.identity.application.GoogleOidcService;
import io.votee.identity.application.IdentityPolicy;
import io.votee.identity.application.LoginPolicy;
import io.votee.identity.application.OidcAccountService;
import io.votee.identity.application.PasswordResetService;
import io.votee.identity.application.PhoneVerificationService;
import io.votee.identity.application.RegisterAccountService;
import io.votee.identity.application.RegistrationPolicy;
import io.votee.identity.application.SigningKeyService;
import io.votee.identity.application.TokenIssuer;
import io.votee.identity.application.VerificationCodes;
import io.votee.identity.application.VerificationPolicy;
import io.votee.identity.application.port.Clock;
import io.votee.identity.application.port.KeyPairFactory;
import io.votee.identity.application.port.MailSender;
import io.votee.identity.application.port.OidcProviderClient;
import io.votee.identity.application.port.OpaqueTokens;
import io.votee.identity.application.port.PasswordHasher;
import io.votee.identity.application.port.SmsSender;
import io.votee.identity.application.port.TokenSigner;
import io.votee.identity.domain.model.Role;
import io.votee.identity.domain.repository.AccountRepository;
import io.votee.identity.domain.repository.AuthChallengeRepository;
import io.votee.identity.domain.repository.ExternalIdentityRepository;
import io.votee.identity.domain.repository.OidcAuthStateRepository;
import io.votee.identity.domain.repository.RefreshTokenRepository;
import io.votee.identity.domain.repository.SigningKeyRepository;
import io.votee.identity.domain.repository.VerificationChallengeRepository;
import io.votee.identity.domain.repository.VerificationSendRepository;

/** Composition root: wires the application services (plain classes, no component scanning). */
@Configuration(proxyBeanMethods = false)
class ApplicationConfig {

    @Bean
    Clock clock() {
        return Instant::now;
    }

    @Bean
    IdentityPolicy identityPolicy(IdentityProperties props) {
        return new IdentityPolicy(props.accessTokenTtl(), props.refreshTokenTtl(), props.keyOverlap());
    }

    @Bean
    TokenIssuer tokenIssuer(TokenSigner signer, OpaqueTokens opaque, RefreshTokenRepository refreshTokens,
                            IdentityPolicy policy, Clock clock) {
        return new TokenIssuer(signer, opaque, refreshTokens, policy, clock);
    }

    @Bean
    VerificationPolicy verificationPolicy(IdentityProperties props) {
        var v = props.verification();
        return new VerificationPolicy(v.codeTtl(), v.maxAttempts(), v.resendCooldown(),
                v.resendBackoffMultiplier(), v.resendMaxCooldown(), v.resendBackoffWindow(),
                v.perAccountDaily(), v.perTargetDaily(), v.perTargetHourly(),
                v.emailDailyBudget(), v.smsDailyBudget(), v.maxSendsPerChallenge(),
                v.phoneQuarantine(), v.zone());
    }

    @Bean
    VerificationCodes verificationCodes(VerificationChallengeRepository challenges, VerificationSendRepository sends,
                                        OpaqueTokens opaque, VerificationPolicy policy) {
        return new VerificationCodes(challenges, sends, opaque, policy);
    }

    @Bean
    RegistrationPolicy registrationPolicy(IdentityProperties props) {
        var r = props.registration();
        return new RegistrationPolicy(Set.copyOf(r.blockedEmailDomains()), r.unverifiedAccountTtl());
    }

    @Bean
    RegisterAccountService registerAccountService(AccountRepository accounts, PasswordHasher hasher, VerificationCodes codes,
                                                  MailSender mail, RegistrationPolicy registrationPolicy, Clock clock) {
        return new RegisterAccountService(accounts, hasher, codes, mail, registrationPolicy, clock);
    }

    @Bean
    EmailVerificationService emailVerificationService(AccountRepository accounts, VerificationCodes codes, MailSender mail,
                                                      Clock clock) {
        return new EmailVerificationService(accounts, codes, mail, clock);
    }

    @Bean
    PhoneVerificationService phoneVerificationService(AccountRepository accounts, VerificationCodes codes, SmsSender sms,
                                                      VerificationPolicy policy, Clock clock) {
        return new PhoneVerificationService(accounts, codes, sms, policy, clock);
    }

    @Bean
    PasswordResetService passwordResetService(AccountRepository accounts, VerificationCodes codes,
                                              AuthChallengeRepository authChallenges, RefreshTokenRepository refreshTokens,
                                              PasswordHasher hasher, OpaqueTokens opaque, MailSender mail,
                                              IdentityProperties props, EmailOtpPolicy emailOtpPolicy, Clock clock) {
        return new PasswordResetService(accounts, codes, authChallenges, refreshTokens, hasher, opaque, mail,
                props.passwordReset().tokenTtl(), emailOtpPolicy, clock);
    }

    @Bean
    EmailOtpPolicy emailOtpPolicy(IdentityProperties props) {
        var l = props.login();
        Set<Role> requiredRoles = l.emailOtpRequiredRoles().stream()
                .filter(s -> s != null && !s.isBlank())
                .map(s -> Role.valueOf(s.trim().toUpperCase(Locale.ROOT)))
                .collect(Collectors.toUnmodifiableSet());
        return new EmailOtpPolicy(requiredRoles, l.emailOtpAfterFailedAttempts(), l.challengeTtl(), l.stepUpMaxAge());
    }

    @Bean
    EmailOtpService emailOtpService(AccountRepository accounts, AuthChallengeRepository authChallenges,
                                    VerificationCodes codes, OpaqueTokens opaque, TokenIssuer tokens, MailSender mail,
                                    EmailOtpPolicy policy, Clock clock) {
        return new EmailOtpService(accounts, authChallenges, codes, opaque, tokens, mail, policy, clock);
    }

    @Bean
    AuthenticationService authenticationService(AccountRepository accounts, RefreshTokenRepository refreshTokens,
                                                PasswordHasher hasher, OpaqueTokens opaque, TokenIssuer tokens,
                                                EmailOtpService emailOtp, IdentityProperties props, Clock clock) {
        return new AuthenticationService(accounts, refreshTokens, hasher, opaque, tokens, emailOtp,
                new LoginPolicy(props.login().maxAttempts(), props.login().lockDuration()), clock);
    }

    @Bean
    OidcAccountService oidcAccountService(AccountRepository accounts, ExternalIdentityRepository externalIdentities,
                                          RegistrationPolicy registrationPolicy, EmailOtpService emailOtp,
                                          TokenIssuer tokens, Clock clock) {
        return new OidcAccountService(accounts, externalIdentities, registrationPolicy, emailOtp, tokens, clock);
    }

    @Bean
    GoogleOidcService googleOidcService(OidcProviderClient oidcClient, OidcAuthStateRepository oidcStates,
                                        OidcAccountService oidcAccounts, OpaqueTokens opaque,
                                        IdentityProperties props, Clock clock) {
        return new GoogleOidcService(oidcClient, oidcStates, oidcAccounts, opaque, props.oidc().google().stateTtl(), clock);
    }

    @Bean
    AccountAccessService accountAccessService(AccountRepository accounts, ExternalIdentityRepository externalIdentities,
                                              Clock clock) {
        return new AccountAccessService(accounts, externalIdentities, clock);
    }

    @Bean
    SigningKeyService signingKeyService(SigningKeyRepository keys, KeyPairFactory factory, IdentityPolicy policy, Clock clock) {
        return new SigningKeyService(keys, factory, policy, clock);
    }

    /** Makes sure a signing key exists and, if configured, that the bootstrap administrator exists. */
    @Bean
    ApplicationRunner bootstrap(SigningKeyService keys, RegisterAccountService accounts, IdentityProperties props) {
        return args -> {
            keys.ensureActive();
            if (props.bootstrapAdminEmail() != null && !props.bootstrapAdminEmail().isBlank()
                    && props.bootstrapAdminPassword() != null) {
                accounts.ensureAdmin(props.bootstrapAdminEmail(), props.bootstrapAdminPassword());
            }
        };
    }
}
