package io.votee.identity.infrastructure.config;

import java.time.Duration;
import java.time.ZoneId;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code votee.identity.*}. The access-token TTL is not settled; 15 minutes is the
 * default. {@code keyOverlap} must exceed the TTL plus the time verifiers cache the JWKS. Verification,
 * login and registration limits are configurable; every value has a default here.
 */
@ConfigurationProperties("votee.identity")
public record IdentityProperties(
        Duration accessTokenTtl,
        Duration refreshTokenTtl,
        Duration keyOverlap,
        Duration signingKeyCache,
        String bootstrapAdminEmail,
        String bootstrapAdminPassword,
        Mail mail,
        Verification verification,
        Login login,
        PasswordReset passwordReset,
        Oidc oidc,
        Registration registration) {
    public IdentityProperties {
        accessTokenTtl = accessTokenTtl == null ? Duration.ofMinutes(15) : accessTokenTtl;
        refreshTokenTtl = refreshTokenTtl == null ? Duration.ofDays(30) : refreshTokenTtl;
        keyOverlap = keyOverlap == null ? accessTokenTtl.plusMinutes(10) : keyOverlap;
        signingKeyCache = signingKeyCache == null ? Duration.ofSeconds(30) : signingKeyCache;
        mail = mail == null ? new Mail(null, null, null, null, null) : mail;
        verification = verification == null
                ? new Verification(null, 0, null, 0, null, null, 0, 0, 0, 0, 0, 0, null, null) : verification;
        login = login == null ? new Login(0, null, null, null, null, 0) : login;
        passwordReset = passwordReset == null ? new PasswordReset(null) : passwordReset;
        oidc = oidc == null ? new Oidc(null) : oidc;
        registration = registration == null ? new Registration(null, null) : registration;
    }

    /**
     * {@code provider}: {@code log} (development default), {@code smtp} (uses {@code spring.mail.*}), or
     * {@code mailtrap-sandbox} (Mailtrap Sandbox HTTP API).
     */
    public record Mail(String provider, String from, String mailtrapApiToken, String mailtrapSandboxId,
                       String mailtrapApiUrl) {
        public Mail {
            provider = provider == null ? "log" : provider;
            from = from == null ? "no-reply@votee.local" : from;
            mailtrapApiUrl = mailtrapApiUrl == null || mailtrapApiUrl.isBlank()
                    ? "https://sandbox.api.mailtrap.io/api/send" : mailtrapApiUrl;
        }
    }

    public record Verification(Duration codeTtl, int maxAttempts, Duration resendCooldown,
                               int resendBackoffMultiplier, Duration resendMaxCooldown, Duration resendBackoffWindow,
                               int perAccountDaily, int perTargetDaily, int perTargetHourly,
                               int emailDailyBudget, int smsDailyBudget, int maxSendsPerChallenge,
                               Duration phoneQuarantine, ZoneId zone) {
        public Verification {
            codeTtl = codeTtl == null ? Duration.ofMinutes(10) : codeTtl;
            maxAttempts = maxAttempts == 0 ? 5 : maxAttempts;
            resendCooldown = resendCooldown == null ? Duration.ofSeconds(60) : resendCooldown;
            resendBackoffMultiplier = resendBackoffMultiplier == 0 ? 2 : resendBackoffMultiplier;
            resendMaxCooldown = resendMaxCooldown == null ? Duration.ofMinutes(15) : resendMaxCooldown;
            resendBackoffWindow = resendBackoffWindow == null ? Duration.ofHours(1) : resendBackoffWindow;
            perAccountDaily = perAccountDaily == 0 ? 5 : perAccountDaily;
            perTargetDaily = perTargetDaily == 0 ? 5 : perTargetDaily;
            perTargetHourly = perTargetHourly == 0 ? 3 : perTargetHourly;
            emailDailyBudget = emailDailyBudget == 0 ? 50_000 : emailDailyBudget;
            smsDailyBudget = smsDailyBudget == 0 ? 10_000 : smsDailyBudget;
            maxSendsPerChallenge = maxSendsPerChallenge == 0 ? 3 : maxSendsPerChallenge;
            phoneQuarantine = phoneQuarantine == null ? Duration.ofDays(30) : phoneQuarantine;
            zone = zone == null ? ZoneId.of("Asia/Ho_Chi_Minh") : zone;
        }
    }

    public record Login(int maxAttempts, Duration lockDuration, Duration challengeTtl, Duration stepUpMaxAge,
                        List<String> emailOtpRequiredRoles, int emailOtpAfterFailedAttempts) {
        public Login {
            maxAttempts = maxAttempts == 0 ? 5 : maxAttempts;
            lockDuration = lockDuration == null ? Duration.ofMinutes(15) : lockDuration;
            challengeTtl = challengeTtl == null ? Duration.ofMinutes(10) : challengeTtl;
            stepUpMaxAge = stepUpMaxAge == null ? Duration.ofMinutes(5) : stepUpMaxAge;
            emailOtpRequiredRoles = emailOtpRequiredRoles == null ? List.of() : List.copyOf(emailOtpRequiredRoles);
        }
    }

    public record PasswordReset(Duration tokenTtl) {
        public PasswordReset {
            tokenTtl = tokenTtl == null ? Duration.ofMinutes(10) : tokenTtl;
        }
    }

    public record Oidc(GoogleOidc google) {
        public Oidc {
            google = google == null
                    ? new GoogleOidc(false, null, null, null, null, null, null, null, null, null) : google;
        }
    }

    public record GoogleOidc(boolean enabled, String clientId, String clientSecret, List<String> allowedRedirectUris,
                             String authorizationUri, String tokenUri, String jwksUri, List<String> issuers,
                             Duration stateTtl, Duration jwksTtl) {
        public GoogleOidc {
            allowedRedirectUris = allowedRedirectUris == null ? List.of() : allowedRedirectUris.stream()
                    .filter(s -> s != null && !s.isBlank()).map(String::trim).toList();
            authorizationUri = authorizationUri == null || authorizationUri.isBlank()
                    ? "https://accounts.google.com/o/oauth2/v2/auth" : authorizationUri;
            tokenUri = tokenUri == null || tokenUri.isBlank()
                    ? "https://oauth2.googleapis.com/token" : tokenUri;
            jwksUri = jwksUri == null || jwksUri.isBlank()
                    ? "https://www.googleapis.com/oauth2/v3/certs" : jwksUri;
            issuers = issuers == null || issuers.isEmpty()
                    ? List.of("https://accounts.google.com", "accounts.google.com") : List.copyOf(issuers);
            stateTtl = stateTtl == null ? Duration.ofMinutes(10) : stateTtl;
            jwksTtl = jwksTtl == null ? Duration.ofMinutes(5) : jwksTtl;
        }
    }

    public record Registration(List<String> blockedEmailDomains, Duration unverifiedAccountTtl) {
        public Registration {
            blockedEmailDomains = blockedEmailDomains == null ? List.of() : List.copyOf(blockedEmailDomains);
            unverifiedAccountTtl = unverifiedAccountTtl == null ? Duration.ofHours(24) : unverifiedAccountTtl;
        }
    }
}
