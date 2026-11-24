package io.votee.identity.domain.model;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** A registered person. Authentication data stays here; other services only see the token claims. */
public record Account(UUID id, Email email, String passwordHash, IdentityLevel level, Set<Role> roles) {
    public Account {
        Objects.requireNonNull(id);
        Objects.requireNonNull(email);
        Objects.requireNonNull(passwordHash);
        if (level == null || level == IdentityLevel.GUEST) throw new IllegalArgumentException("an account is at least ACCOUNT level");
        roles = Set.copyOf(roles);
    }

    public static Account register(UUID id, Email email, String passwordHash) {
        return new Account(id, email, passwordHash, IdentityLevel.ACCOUNT, Set.of());
    }

    /** The token subject: the account id. Guests use their own "g_" ids, so the two never collide. */
    public String subject() {
        return id.toString();
    }

    public Account withAccess(IdentityLevel newLevel, Set<Role> newRoles) {
        return new Account(id, email, passwordHash, newLevel, newRoles);
    }
}
