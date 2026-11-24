package io.votee.identity.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.identity.domain.model.SigningKey;
import io.votee.identity.domain.repository.SigningKeyRepository;

/** {@code signing_key}; a partial unique index allows exactly one ACTIVE key. */
@Repository
class JdbcSigningKeyRepository implements SigningKeyRepository {
    private static final String COLUMNS = "kid, private_key, public_key, status, created_at, valid_until";

    private final JdbcClient jdbc;

    JdbcSigningKeyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<SigningKey> findActive() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM signing_key WHERE status = 'ACTIVE'").query((rs, i) -> map(rs)).optional();
    }

    @Override
    public boolean insertActiveIfNone(SigningKey k) {
        return jdbc.sql("""
                INSERT INTO signing_key (kid, private_key, public_key, status, created_at)
                VALUES (:kid, :priv, :pub, 'ACTIVE', :now) ON CONFLICT DO NOTHING
                """).param("kid", k.kid()).param("priv", k.privateKey()).param("pub", k.publicKey())
                .param("now", Timestamp.from(k.createdAt())).update() == 1;
    }

    @Override
    public void rotate(SigningKey next, Instant validUntil, Instant now) {
        // Retire first: the unique index allows only one ACTIVE row, and a concurrent rotation
        // serializes on the retired row's lock.
        jdbc.sql("UPDATE signing_key SET status = 'RETIRED', valid_until = :until WHERE status = 'ACTIVE'")
                .param("until", Timestamp.from(validUntil)).update();
        jdbc.sql("""
                INSERT INTO signing_key (kid, private_key, public_key, status, created_at)
                VALUES (:kid, :priv, :pub, 'ACTIVE', :now)
                """).param("kid", next.kid()).param("priv", next.privateKey()).param("pub", next.publicKey())
                .param("now", Timestamp.from(now)).update();
    }

    @Override
    public List<SigningKey> findPublishable(Instant now) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM signing_key WHERE status = 'ACTIVE' OR valid_until > :now ORDER BY created_at DESC")
                .param("now", Timestamp.from(now)).query((rs, i) -> map(rs)).list();
    }

    private static SigningKey map(ResultSet rs) throws SQLException {
        Timestamp until = rs.getTimestamp(6);
        return new SigningKey(rs.getString(1), rs.getString(2), rs.getString(3), SigningKey.Status.valueOf(rs.getString(4)),
                rs.getTimestamp(5).toInstant(), until == null ? null : until.toInstant());
    }
}
