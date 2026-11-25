package io.votee.identity.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * A registered person. Authentication data stays here; other services only see the token claims.
 * {@code emailVerifiedAt} is null until the owner proves the mailbox; such an account cannot log in.
 * {@code phone} is set only once the owner proved it, so a bound phone is always a verified one.
 */
public record Account(UUID id, Email email, String passwordHash, IdentityLevel level, Set<Role> roles,
                      Instant createdAt, Instant emailVerifiedAt, PhoneNumber phone) {
    public Account {
        Objects.requireNonNull(id);
        Objects.requireNonNull(email);
        Objects.requireNonNull(passwordHash);
        Objects.requireNonNull(createdAt);
        if (level == null || level == IdentityLevel.GUEST) throw new IllegalArgumentException("an account is at least ACCOUNT level");
        roles = Set.copyOf(roles);
    }

    public static Account register(UUID id, Email email, String passwordHash, Instant now) {
        return new Account(id, email, passwordHash, IdentityLevel.ACCOUNT, Set.of(), now, null, null);
    }

    /** The token subject: the account id. Guests use their own "g_" ids, so the two never collide. */
    public String subject() {
        return id.toString();
    }

    public boolean emailVerified() {
        return emailVerifiedAt != null;
    }

    public Account withAccess(IdentityLevel newLevel, Set<Role> newRoles) {
        return new Account(id, email, passwordHash, newLevel, newRoles, createdAt, emailVerifiedAt, phone);
    }

    public Account withEmailVerified(Instant at) {
        return new Account(id, email, passwordHash, level, roles, createdAt, at, phone);
    }

    /** A proven phone makes the account VERIFIED_ACCOUNT (ADR-0010: the level campaigns may require). */
    public Account withPhone(PhoneNumber verified) {
        Objects.requireNonNull(verified);
        return new Account(id, email, passwordHash, IdentityLevel.VERIFIED_ACCOUNT, roles, createdAt, emailVerifiedAt, verified);
    }

    /**
     * Without a phone the account is back to ACCOUNT, including when an operator had raised it: the level
     * must not outlive the proof a person can take to another account.
     */
    public Account withoutPhone() {
        return new Account(id, email, passwordHash, IdentityLevel.ACCOUNT, roles, createdAt, emailVerifiedAt, null);
    }
}
