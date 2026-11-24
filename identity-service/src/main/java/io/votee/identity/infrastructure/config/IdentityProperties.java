package io.votee.identity.infrastructure.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code votee.identity.*}. The access-token TTL is an open question in ADR-0010; 15 minutes is the
 * default. {@code keyOverlap} must exceed the TTL plus the time verifiers cache the JWKS.
 */
@ConfigurationProperties("votee.identity")
public record IdentityProperties(
        Duration accessTokenTtl,
        Duration refreshTokenTtl,
        Duration keyOverlap,
        Duration signingKeyCache,
        boolean cookieSecure,
        String bootstrapAdminEmail,
        String bootstrapAdminPassword) {

    public IdentityProperties {
        accessTokenTtl = accessTokenTtl == null ? Duration.ofMinutes(15) : accessTokenTtl;
        refreshTokenTtl = refreshTokenTtl == null ? Duration.ofDays(30) : refreshTokenTtl;
        keyOverlap = keyOverlap == null ? accessTokenTtl.plusMinutes(10) : keyOverlap;
        signingKeyCache = signingKeyCache == null ? Duration.ofSeconds(30) : signingKeyCache;
    }
}
