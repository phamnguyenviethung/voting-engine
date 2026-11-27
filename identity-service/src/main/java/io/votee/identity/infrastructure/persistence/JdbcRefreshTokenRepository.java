package io.votee.identity.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.identity.domain.model.RefreshToken;
import io.votee.identity.domain.repository.RefreshTokenRepository;

/** {@code refresh_token}. */
@Repository
class JdbcRefreshTokenRepository implements RefreshTokenRepository {
    private final JdbcClient jdbc;

    JdbcRefreshTokenRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(RefreshToken t, Instant now) {
        jdbc.sql("""
                INSERT INTO refresh_token (token_hash, family_id, account_id, expires_at, created_at)
                VALUES (:h, :f, :a, :exp, :now)
                """).param("h", t.tokenHash()).param("f", t.familyId()).param("a", t.accountId())
                .param("exp", Timestamp.from(t.expiresAt())).param("now", Timestamp.from(now)).update();
    }

    @Override
    public Optional<RefreshToken> consume(String tokenHash, Instant now) {
        return jdbc.sql("""
                UPDATE refresh_token SET used_at = :now
                 WHERE token_hash = :h AND used_at IS NULL AND revoked_at IS NULL AND expires_at > :now
                RETURNING token_hash, family_id, account_id, expires_at
                """).param("h", tokenHash).param("now", Timestamp.from(now))
                .query((rs, i) -> new RefreshToken(rs.getString(1), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                        rs.getTimestamp(4).toInstant()))
                .optional();
    }

    @Override
    public Optional<UUID> familyOf(String tokenHash) {
        return jdbc.sql("SELECT family_id FROM refresh_token WHERE token_hash = :h").param("h", tokenHash)
                .query(UUID.class).optional();
    }

    @Override
    public void revokeFamily(UUID familyId, Instant now) {
        jdbc.sql("UPDATE refresh_token SET revoked_at = :now WHERE family_id = :f AND revoked_at IS NULL")
                .param("f", familyId).param("now", Timestamp.from(now)).update();
    }

    @Override
    public void revokeAllByAccount(UUID accountId, Instant now) {
        jdbc.sql("UPDATE refresh_token SET revoked_at = :now WHERE account_id = :a AND revoked_at IS NULL")
                .param("a", accountId).param("now", Timestamp.from(now)).update();
    }
}
