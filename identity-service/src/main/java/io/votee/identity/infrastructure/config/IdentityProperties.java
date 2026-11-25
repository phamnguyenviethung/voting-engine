package io.votee.identity.infrastructure.config;

import java.time.Duration;
import java.time.ZoneId;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code votee.identity.*}. The access-token TTL is an open question in ADR-0010; 15 minutes is the
 * default. {@code keyOverlap} must exceed the TTL plus the time verifiers cache the JWKS. Verification,
 * login and registration limits are ADR-0015; every value has a default here.
 */
@ConfigurationProperties("votee.identity")
public record IdentityProperties(
        Duration accessTokenTtl,
        Duration refreshTokenTtl,
        Duration keyOverlap,
        Duration signingKeyCache,
        boolean cookieSecure,
        String bootstrapAdminEmail,
        String bootstrapAdminPassword,
        Mail mail,
        Verification verification,
        Login login,
        Registration registration) {
    public IdentityProperties {
        accessTokenTtl = accessTokenTtl == null ? Duration.ofMinutes(15) : accessTokenTtl;
        refreshTokenTtl = refreshTokenTtl == null ? Duration.ofDays(30) : refreshTokenTtl;
        keyOverlap = keyOverlap == null ? accessTokenTtl.plusMinutes(10) : keyOverlap;
        signingKeyCache = signingKeyCache == null ? Duration.ofSeconds(30) : signingKeyCache;
        mail = mail == null ? new Mail(null, null) : mail;
        verification = verification == null ? new Verification(null, 0, null, 0, 0, 0, null, null) : verification;
        login = login == null ? new Login(0, null) : login;
        registration = registration == null ? new Registration(null, null) : registration;
    }

    /** {@code provider}: {@code log} (development default) or {@code smtp} (uses {@code spring.mail.*}). */
    public record Mail(String provider, String from) {
        public Mail {
            provider = provider == null ? "log" : provider;
            from = from == null ? "no-reply@votee.local" : from;
        }
    }

    public record Verification(Duration codeTtl, int maxAttempts, Duration resendCooldown, int perAccountDaily,
                               int perTargetDaily, int smsDailyBudget, Duration phoneQuarantine, ZoneId zone) {
        public Verification {
            codeTtl = codeTtl == null ? Duration.ofMinutes(10) : codeTtl;
            maxAttempts = maxAttempts == 0 ? 5 : maxAttempts;
            resendCooldown = resendCooldown == null ? Duration.ofSeconds(60) : resendCooldown;
            perAccountDaily = perAccountDaily == 0 ? 5 : perAccountDaily;
            perTargetDaily = perTargetDaily == 0 ? 5 : perTargetDaily;
            smsDailyBudget = smsDailyBudget == 0 ? 10_000 : smsDailyBudget;
            phoneQuarantine = phoneQuarantine == null ? Duration.ofDays(30) : phoneQuarantine;
            zone = zone == null ? ZoneId.of("Asia/Ho_Chi_Minh") : zone;
        }
    }

    public record Login(int maxAttempts, Duration lockDuration) {
        public Login {
            maxAttempts = maxAttempts == 0 ? 5 : maxAttempts;
            lockDuration = lockDuration == null ? Duration.ofMinutes(15) : lockDuration;
        }
    }

    public record Registration(List<String> blockedEmailDomains, Duration unverifiedAccountTtl) {
        public Registration {
            blockedEmailDomains = blockedEmailDomains == null ? List.of() : List.copyOf(blockedEmailDomains);
            unverifiedAccountTtl = unverifiedAccountTtl == null ? Duration.ofHours(24) : unverifiedAccountTtl;
        }
    }
}
