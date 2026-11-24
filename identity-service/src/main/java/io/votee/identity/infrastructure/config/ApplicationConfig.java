package io.votee.identity.infrastructure.config;

import java.time.Instant;

import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.votee.identity.application.AccountAccessService;
import io.votee.identity.application.AuthenticationService;
import io.votee.identity.application.GuestService;
import io.votee.identity.application.IdentityPolicy;
import io.votee.identity.application.RegisterAccountService;
import io.votee.identity.application.SigningKeyService;
import io.votee.identity.application.TokenIssuer;
import io.votee.identity.application.port.Clock;
import io.votee.identity.application.port.KeyPairFactory;
import io.votee.identity.application.port.OpaqueTokens;
import io.votee.identity.application.port.PasswordHasher;
import io.votee.identity.application.port.TokenSigner;
import io.votee.identity.domain.repository.AccountRepository;
import io.votee.identity.domain.repository.GuestRepository;
import io.votee.identity.domain.repository.RefreshTokenRepository;
import io.votee.identity.domain.repository.SigningKeyRepository;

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
    RegisterAccountService registerAccountService(AccountRepository accounts, PasswordHasher hasher, Clock clock) {
        return new RegisterAccountService(accounts, hasher, clock);
    }

    @Bean
    AuthenticationService authenticationService(AccountRepository accounts, RefreshTokenRepository refreshTokens,
                                                PasswordHasher hasher, OpaqueTokens opaque, TokenIssuer tokens, Clock clock) {
        return new AuthenticationService(accounts, refreshTokens, hasher, opaque, tokens, clock);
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
