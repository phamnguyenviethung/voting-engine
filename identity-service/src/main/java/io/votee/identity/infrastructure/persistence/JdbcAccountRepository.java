package io.votee.identity.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.Email;
import io.votee.identity.domain.model.IdentityLevel;
import io.votee.identity.domain.model.PhoneNumber;
import io.votee.identity.domain.model.Role;
import io.votee.identity.domain.repository.AccountRepository;

/** {@code account} and {@code phone_release}. */
@Repository
class JdbcAccountRepository implements AccountRepository {
    private static final String COLUMNS =
            "id, email, password_hash, identity_level, roles, created_at, email_verified_at, phone, email_otp_required";
    /** The phone is free for :id: no other account holds it and no other account released it after :releasedAfter. */
    private static final String PHONE_FREE = """
            NOT EXISTS (SELECT 1 FROM account o WHERE o.phone = :phone AND o.id <> :id)
            AND NOT EXISTS (SELECT 1 FROM phone_release r
                            WHERE r.phone = :phone AND r.account_id <> :id AND r.released_at > :releasedAfter)
            """;

    private final JdbcClient jdbc;

    JdbcAccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertIfEmailFree(Account a, Instant now) {
        return jdbc.sql("""
                INSERT INTO account (id, email, email_canonical, password_hash, identity_level, roles, created_at, updated_at,
                                     email_verified_at)
                VALUES (:id, :email, :canonical, :hash, :level, :roles, :createdAt, :now, :verifiedAt)
                ON CONFLICT (email_canonical) DO NOTHING
                """).param("id", a.id()).param("email", a.email().value()).param("canonical", a.email().canonical())
                .param("hash", a.passwordHash(), Types.VARCHAR).param("level", a.level().name()).param("roles", encode(a.roles()))
                .param("createdAt", Timestamp.from(a.createdAt())).param("now", Timestamp.from(now))
                .param("verifiedAt", timestamp(a.emailVerifiedAt()))
                .update() == 1;
    }

    @Override
    public void deleteUnverified(Email email, Instant createdBefore) {
        jdbc.sql("DELETE FROM account WHERE email_canonical = :c AND email_verified_at IS NULL AND created_at < :before")
                .param("c", email.canonical()).param("before", Timestamp.from(createdBefore)).update();
    }

    @Override
    public boolean deleteUnverifiedById(UUID id) {
        return jdbc.sql("DELETE FROM account WHERE id = :id AND email_verified_at IS NULL")
                .param("id", id).update() == 1;
    }

    @Override
    public Optional<Account> findByEmail(Email email) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM account WHERE email_canonical = :c").param("c", email.canonical())
                .query((rs, i) -> map(rs)).optional();
    }

    @Override
    public Optional<Account> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM account WHERE id = :id").param("id", id)
                .query((rs, i) -> map(rs)).optional();
    }

    @Override
    public Optional<Account> lockById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM account WHERE id = :id FOR UPDATE").param("id", id)
                .query((rs, i) -> map(rs)).optional();
    }

    @Override
    public void updateAccess(Account a, Instant now) {
        jdbc.sql("""
                UPDATE account SET identity_level = :level, roles = :roles, email_otp_required = :otp, updated_at = :now
                 WHERE id = :id
                """).param("level", a.level().name()).param("roles", encode(a.roles())).param("otp", a.emailOtpRequired())
                .param("now", Timestamp.from(now)).param("id", a.id()).update();
    }

    @Override
    public void markEmailVerified(UUID id, Instant now) {
        jdbc.sql("UPDATE account SET email_verified_at = :now, updated_at = :now WHERE id = :id AND email_verified_at IS NULL")
                .param("now", Timestamp.from(now)).param("id", id).update();
    }

    @Override
    public void updatePassword(UUID id, String passwordHash, Instant now) {
        jdbc.sql("UPDATE account SET password_hash = :hash, login_attempts = 0, locked_until = NULL, updated_at = :now WHERE id = :id")
                .param("hash", passwordHash).param("now", Timestamp.from(now)).param("id", id).update();
    }

    @Override
    public void updateEmailOtpRequired(UUID id, boolean required, Instant now) {
        jdbc.sql("UPDATE account SET email_otp_required = :otp, updated_at = :now WHERE id = :id")
                .param("otp", required).param("now", Timestamp.from(now)).param("id", id).update();
    }

    @Override
    public OptionalInt claimLoginAttempt(UUID id, int maxAttempts, Instant now, Instant lockUntil) {
        // In SET, column names are the old values. A lock that has passed (locked_until <= now) restarts the count at 1.
        // RETURNING login_attempts - 1 reports the prior consecutive failure count atomically.
        return jdbc.sql("""
                UPDATE account SET
                    login_attempts = CASE WHEN locked_until <= :now THEN 1 ELSE login_attempts + 1 END,
                    locked_until   = CASE WHEN (CASE WHEN locked_until <= :now THEN 1 ELSE login_attempts + 1 END) >= :max
                                          THEN CAST(:lockUntil AS timestamptz) END
                WHERE id = :id AND (locked_until IS NULL OR locked_until <= :now)
                RETURNING login_attempts - 1
                """).param("id", id).param("max", maxAttempts).param("now", Timestamp.from(now))
                .param("lockUntil", Timestamp.from(lockUntil)).query(Integer.class).optional()
                .map(OptionalInt::of).orElseGet(OptionalInt::empty);
    }

    @Override
    public void clearLoginAttempts(UUID id) {
        jdbc.sql("UPDATE account SET login_attempts = 0, locked_until = NULL WHERE id = :id").param("id", id).update();
    }

    @Override
    public boolean phoneAvailable(PhoneNumber phone, UUID accountId, Instant releasedAfter) {
        return jdbc.sql("SELECT " + PHONE_FREE).param("phone", phone.value()).param("id", accountId)
                .param("releasedAfter", Timestamp.from(releasedAfter)).query(Boolean.class).single();
    }

    @Override
    public boolean bindPhone(Account a, Instant now, Instant releasedAfter) {
        try {
            return jdbc.sql("UPDATE account SET phone = :phone, identity_level = :level, updated_at = :now WHERE id = :id AND "
                            + PHONE_FREE)
                    .param("phone", a.phone().value()).param("level", a.level().name()).param("now", Timestamp.from(now))
                    .param("id", a.id()).param("releasedAfter", Timestamp.from(releasedAfter)).update() == 1;
        } catch (DuplicateKeyException concurrentBind) {
            return false; // another account bound it between the check and the update; the transaction is rolled back
        }
    }

    @Override
    public void clearPhone(Account a, Instant now) {
        jdbc.sql("UPDATE account SET phone = NULL, identity_level = :level, updated_at = :now WHERE id = :id")
                .param("level", a.level().name()).param("now", Timestamp.from(now)).param("id", a.id()).update();
    }

    @Override
    public void recordPhoneRelease(UUID accountId, PhoneNumber phone, Instant now) {
        jdbc.sql("INSERT INTO phone_release (phone, account_id, released_at) VALUES (:phone, :id, :now)")
                .param("phone", phone.value()).param("id", accountId).param("now", Timestamp.from(now)).update();
    }

    private static Account map(ResultSet rs) throws SQLException {
        Timestamp verified = rs.getTimestamp(7);
        String phone = rs.getString(8);
        return new Account(rs.getObject(1, UUID.class), new Email(rs.getString(2)), rs.getString(3),
                IdentityLevel.valueOf(rs.getString(4)), decode(rs.getString(5)), rs.getTimestamp(6).toInstant(),
                verified == null ? null : verified.toInstant(), phone == null ? null : new PhoneNumber(phone),
                rs.getBoolean(9));
    }

    private static Timestamp timestamp(Instant at) {
        return at == null ? null : Timestamp.from(at);
    }

    private static String encode(Set<Role> roles) {
        return roles.stream().map(Role::name).sorted().collect(Collectors.joining(","));
    }

    private static Set<Role> decode(String roles) {
        if (roles == null || roles.isBlank()) return Set.of();
        EnumSet<Role> out = EnumSet.noneOf(Role.class);
        Arrays.stream(roles.split(",")).map(Role::valueOf).forEach(out::add);
        return out;
    }
}
