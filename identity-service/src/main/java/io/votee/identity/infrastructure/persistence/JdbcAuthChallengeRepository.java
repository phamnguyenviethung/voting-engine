package io.votee.identity.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.identity.domain.model.AuthChallenge;
import io.votee.identity.domain.model.AuthMethod;
import io.votee.identity.domain.repository.AuthChallengeRepository;

/** {@code auth_challenge}. */
@Repository
class JdbcAuthChallengeRepository implements AuthChallengeRepository {
    private static final String COLUMNS = "id, token_hash, account_id, purpose, auth_method, expires_at, consumed_at";

    private final JdbcClient jdbc;

    JdbcAuthChallengeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(AuthChallenge c, Instant now) {
        jdbc.sql("""
                INSERT INTO auth_challenge (id, token_hash, account_id, purpose, auth_method, expires_at, created_at)
                VALUES (:id, :hash, :account, :purpose, :method, :expires, :now)
                """).param("id", c.id()).param("hash", c.tokenHash()).param("account", c.accountId())
                .param("purpose", c.purpose().name())
                .param("method", c.authMethod() == null ? null : c.authMethod().name())
                .param("expires", Timestamp.from(c.expiresAt())).param("now", Timestamp.from(now)).update();
    }

    @Override
    public Optional<AuthChallenge> findActive(String tokenHash, AuthChallenge.Purpose purpose, Instant now) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM auth_challenge "
                + "WHERE token_hash = :hash AND purpose = :purpose AND consumed_at IS NULL AND expires_at > :now")
                .param("hash", tokenHash).param("purpose", purpose.name()).param("now", Timestamp.from(now))
                .query((rs, i) -> map(rs)).optional();
    }

    @Override
    public Optional<AuthChallenge> consumeByTokenHash(String tokenHash, AuthChallenge.Purpose purpose, Instant now) {
        return jdbc.sql("UPDATE auth_challenge SET consumed_at = :now "
                + "WHERE token_hash = :hash AND purpose = :purpose AND consumed_at IS NULL AND expires_at > :now "
                + "RETURNING " + COLUMNS)
                .param("hash", tokenHash).param("purpose", purpose.name()).param("now", Timestamp.from(now))
                .query((rs, i) -> map(rs)).optional();
    }

    @Override
    public boolean consume(UUID id, Instant now) {
        return jdbc.sql("""
                UPDATE auth_challenge SET consumed_at = :now
                 WHERE id = :id AND consumed_at IS NULL AND expires_at > :now
                """).param("id", id).param("now", Timestamp.from(now)).update() == 1;
    }

    @Override
    public boolean claimSend(UUID id, int maxSends, Instant now) {
        return jdbc.sql("""
                UPDATE auth_challenge SET send_count = send_count + 1
                 WHERE id = :id AND consumed_at IS NULL AND expires_at > :now AND send_count < :max
                """).param("id", id).param("now", Timestamp.from(now)).param("max", maxSends).update() == 1;
    }

    @Override
    public void revokeAllForAccount(UUID accountId, AuthChallenge.Purpose purpose, Instant now) {
        jdbc.sql("""
                UPDATE auth_challenge SET consumed_at = :now
                 WHERE account_id = :account AND purpose = :purpose AND consumed_at IS NULL
                """).param("account", accountId).param("purpose", purpose.name()).param("now", Timestamp.from(now)).update();
    }

    @Override
    public int deleteExpiredBefore(Instant expiredBefore) {
        return jdbc.sql("DELETE FROM auth_challenge WHERE expires_at < :before")
                .param("before", Timestamp.from(expiredBefore)).update();
    }

    private static AuthChallenge map(ResultSet rs) throws SQLException {
        String method = rs.getString(5);
        Timestamp consumed = rs.getTimestamp(7);
        return new AuthChallenge(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                AuthChallenge.Purpose.valueOf(rs.getString(4)), method == null ? null : AuthMethod.valueOf(method),
                rs.getTimestamp(6).toInstant(), consumed == null ? null : consumed.toInstant());
    }
}
