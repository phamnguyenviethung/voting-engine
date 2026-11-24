package io.votee.platform.auth;

import java.util.Set;

/** The verified identity behind a request, taken from the access token. */
public record Caller(String subject, String actorType, IdentityLevel level, Set<String> roles) {
    public static final String ADMIN_ROLE = "ADMIN";

    public boolean isAdmin() {
        return roles.contains(ADMIN_ROLE);
    }
}
