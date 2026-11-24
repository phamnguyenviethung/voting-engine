package io.votee.identity.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.Email;
import io.votee.identity.domain.model.IdentityLevel;
import io.votee.identity.domain.model.Role;
import io.votee.identity.domain.repository.AccountRepository;

/** {@code account}. */
@Repository
class JdbcAccountRepository implements AccountRepository {
    private static final String COLUMNS = "id, email, password_hash, identity_level, roles";

    private final JdbcClient jdbc;

    JdbcAccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertIfEmailFree(Account a, Instant now) {
        return jdbc.sql("""
                INSERT INTO account (id, email, password_hash, identity_level, roles, created_at, updated_at)
                VALUES (:id, :email, :hash, :level, :roles, :now, :now)
                ON CONFLICT (email) DO NOTHING
                """).param("id", a.id()).param("email", a.email().value()).param("hash", a.passwordHash())
                .param("level", a.level().name()).param("roles", encode(a.roles())).param("now", Timestamp.from(now))
                .update() == 1;
    }

    @Override
    public Optional<Account> findByEmail(Email email) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM account WHERE email = :e").param("e", email.value())
                .query((rs, i) -> map(rs)).optional();
    }

    @Override
    public Optional<Account> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM account WHERE id = :id").param("id", id)
                .query((rs, i) -> map(rs)).optional();
    }

    @Override
    public void updateAccess(Account a, Instant now) {
        jdbc.sql("UPDATE account SET identity_level = :level, roles = :roles, updated_at = :now WHERE id = :id")
                .param("level", a.level().name()).param("roles", encode(a.roles())).param("now", Timestamp.from(now))
                .param("id", a.id()).update();
    }

    private static Account map(ResultSet rs) throws SQLException {
        return new Account(rs.getObject(1, UUID.class), new Email(rs.getString(2)), rs.getString(3),
                IdentityLevel.valueOf(rs.getString(4)), decode(rs.getString(5)));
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
