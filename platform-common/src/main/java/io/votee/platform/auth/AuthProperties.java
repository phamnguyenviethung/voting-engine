package io.votee.platform.auth;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code votee.auth.*}. Keys come from {@code jwks-url} (identity-service) or, for tests, from an
 * inline {@code jwks} document. Requests matching {@code public-paths} are not authenticated.
 * {@code required-role} is needed on every other request, except that a caller holding one of {@code read-roles}
 * may make GET requests (an auditor reads what an administrator manages).
 */
@ConfigurationProperties("votee.auth")
public record AuthProperties(
        String issuer,
        String audience,
        String jwksUrl,
        String jwks,
        Duration jwksTtl,
        Duration skew,
        List<String> publicPaths,
        String requiredRole,
        IdentityLevel minIdentity,
        List<String> readRoles) {

    /** API documentation (springdoc) is public: the spec and Swagger UI never need a token. */
    static final List<String> DEFAULT_PUBLIC_PATHS = List.of(
            "/actuator/**", "/internal/**", "/v3/api-docs*", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html");

    public AuthProperties {
        issuer = issuer == null || issuer.isBlank() ? "votee-identity" : issuer;
        audience = audience == null || audience.isBlank() ? "votee" : audience;
        jwksTtl = jwksTtl == null ? Duration.ofMinutes(5) : jwksTtl;
        skew = skew == null ? Duration.ofSeconds(5) : skew;
        publicPaths = publicPaths == null ? DEFAULT_PUBLIC_PATHS : List.copyOf(publicPaths);
        requiredRole = requiredRole == null || requiredRole.isBlank() ? null : requiredRole;
        readRoles = readRoles == null ? List.of() : List.copyOf(readRoles);
    }
}
