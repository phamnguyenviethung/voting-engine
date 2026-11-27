package io.votee.identity.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * A registered person. Authentication data stays here; other services only see the token claims.
 * {@code emailVerifiedAt} is null until the owner proves the mailbox; such an account cannot log in.
 * {@code passwordHash} is null for passwordless accounts created via an external OIDC provider until a password is set.
 * {@code phone} is set only once the owner proved it, so a bound phone is always a verified one.
 */
public record Account(UUID id, Email email, String passwordHash, IdentityLevel level, Set<Role> roles,
                      Instant createdAt, Instant emailVerifiedAt, PhoneNumber phone, boolean emailOtpRequired) {
    public Account {
        Objects.requireNonNull(id);
        Objects.requireNonNull(email);
        Objects.requireNonNull(createdAt);
        if (level == null) throw new IllegalArgumentException("identity level is required");
        roles = Set.copyOf(roles);
    }

    public static Account register(UUID id, Email email, String passwordHash, Instant now) {
        Objects.requireNonNull(passwordHash);
        return new Account(id, email, passwordHash, IdentityLevel.ACCOUNT, Set.of(), now, null, null, false);
    }

    /** Creates a passwordless account whose email was already verified by a trusted OIDC provider. */
    public static Account registerOidc(UUID id, Email email, Instant now) {
        return new Account(id, email, null, IdentityLevel.ACCOUNT, Set.of(), now, now, null, false);
    }

    /** The token subject: the account id. */
    public String subject() {
        return id.toString();
    }

    public boolean emailVerified() {
        return emailVerifiedAt != null;
    }

    public boolean hasPassword() {
        return passwordHash != null;
    }

    public boolean isPrivileged() {
        return roles.contains(Role.ADMIN) || roles.contains(Role.AUDITOR);
    }

    public Account withAccess(IdentityLevel newLevel, Set<Role> newRoles) {
        return new Account(id, email, passwordHash, newLevel, newRoles, createdAt, emailVerifiedAt, phone, emailOtpRequired);
    }

    public Account withEmailVerified(Instant at) {
        return new Account(id, email, passwordHash, level, roles, createdAt, at, phone, emailOtpRequired);
    }

    public Account withPasswordHash(String newHash) {
        Objects.requireNonNull(newHash);
        return new Account(id, email, newHash, level, roles, createdAt, emailVerifiedAt, phone, emailOtpRequired);
    }

    public Account withEmailOtpRequired(boolean required) {
        return new Account(id, email, passwordHash, level, roles, createdAt, emailVerifiedAt, phone, required);
    }

    /** A proven phone makes the account VERIFIED_ACCOUNT. */
    public Account withPhone(PhoneNumber verified) {
        Objects.requireNonNull(verified);
        return new Account(id, email, passwordHash, IdentityLevel.VERIFIED_ACCOUNT, roles, createdAt, emailVerifiedAt,
                verified, emailOtpRequired);
    }

    /**
     * Without a phone the account is back to ACCOUNT, including when an operator had raised it: the level
     * must not outlive the proof a person can take to another account.
     */
    public Account withoutPhone() {
        return new Account(id, email, passwordHash, IdentityLevel.ACCOUNT, roles, createdAt, emailVerifiedAt, null,
                emailOtpRequired);
    }
}
