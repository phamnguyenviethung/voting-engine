package io.votee.identity.infrastructure.config;

import java.time.Instant;
import java.util.Set;

import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.votee.identity.application.AccountAccessService;
import io.votee.identity.application.AuthenticationService;
import io.votee.identity.application.EmailVerificationService;
import io.votee.identity.application.GuestService;
import io.votee.identity.application.IdentityPolicy;
import io.votee.identity.application.LoginPolicy;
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
import io.votee.identity.application.port.OpaqueTokens;
import io.votee.identity.application.port.PasswordHasher;
import io.votee.identity.application.port.SmsSender;
import io.votee.identity.application.port.TokenSigner;
import io.votee.identity.domain.repository.AccountRepository;
import io.votee.identity.domain.repository.GuestRepository;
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
        return new VerificationPolicy(v.codeTtl(), v.maxAttempts(), v.resendCooldown(), v.perAccountDaily(), v.perTargetDaily(),
                v.smsDailyBudget(), v.phoneQuarantine(), v.zone());
    }

    @Bean
    VerificationCodes verificationCodes(VerificationChallengeRepository challenges, VerificationSendRepository sends,
                                        OpaqueTokens opaque, VerificationPolicy policy) {
        return new VerificationCodes(challenges, sends, opaque, policy);
    }

    @Bean
    RegisterAccountService registerAccountService(AccountRepository accounts, PasswordHasher hasher, VerificationCodes codes,
                                                  MailSender mail, IdentityProperties props, Clock clock) {
        var r = props.registration();
        return new RegisterAccountService(accounts, hasher, codes, mail,
                new RegistrationPolicy(Set.copyOf(r.blockedEmailDomains()), r.unverifiedAccountTtl()), clock);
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
    AuthenticationService authenticationService(AccountRepository accounts, RefreshTokenRepository refreshTokens,
                                                PasswordHasher hasher, OpaqueTokens opaque, TokenIssuer tokens,
                                                IdentityProperties props, Clock clock) {
        return new AuthenticationService(accounts, refreshTokens, hasher, opaque, tokens,
                new LoginPolicy(props.login().maxAttempts(), props.login().lockDuration()), clock);
    }

    @Bean
    GuestService guestService(GuestRepository guests, OpaqueTokens opaque, TokenIssuer tokens, Clock clock) {
        return new GuestService(guests, opaque, tokens, clock);
    }

    @Bean
    AccountAccessService accountAccessService(AccountRepository accounts, Clock clock) {
        return new AccountAccessService(accounts, clock);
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
