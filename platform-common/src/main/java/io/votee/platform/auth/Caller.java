package io.votee.platform.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/** The verified identity behind a request, taken from the access token. */
public record Caller(String subject, String actorType, IdentityLevel level, Set<String> roles,
                     List<String> authMethods, Instant otpVerifiedAt) {
    public static final String ADMIN_ROLE = "ADMIN";

    public Caller {
        roles = roles == null ? Set.of() : Set.copyOf(roles);
        authMethods = authMethods == null ? List.of() : List.copyOf(authMethods);
    }

    public Caller(String subject, String actorType, IdentityLevel level, Set<String> roles) {
        this(subject, actorType, level, roles, List.of(), null);
    }

    public boolean isAdmin() {
        return roles.contains(ADMIN_ROLE);
    }

    /** True if the token proves an OTP step-up performed within {@code maxAge} of {@code now}. */
    public boolean hasRecentOtp(Instant now, Duration maxAge) {
        return otpVerifiedAt != null && !otpVerifiedAt.plus(maxAge).isBefore(now);
    }
}
