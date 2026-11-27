package io.votee.identity.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.identity.domain.model.AuthProvider;
import io.votee.identity.domain.model.OidcAuthState;
import io.votee.identity.domain.repository.OidcAuthStateRepository;

/** {@code oidc_auth_state}. */
@Repository
class JdbcOidcAuthStateRepository implements OidcAuthStateRepository {
    private final JdbcClient jdbc;

    JdbcOidcAuthStateRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(OidcAuthState s, Instant now) {
        jdbc.sql("""
                INSERT INTO oidc_auth_state (state_hash, provider, nonce, code_verifier, redirect_uri, expires_at, created_at)
                VALUES (:hash, :provider, :nonce, :verifier, :redirect, :expires, :now)
                """).param("hash", s.stateHash()).param("provider", s.provider().name()).param("nonce", s.nonce())
                .param("verifier", s.codeVerifier()).param("redirect", s.redirectUri())
                .param("expires", Timestamp.from(s.expiresAt())).param("now", Timestamp.from(now)).update();
    }

    @Override
    public Optional<OidcAuthState> consume(String stateHash, AuthProvider provider, Instant now) {
        return jdbc.sql("""
                UPDATE oidc_auth_state SET consumed_at = :now
                 WHERE state_hash = :hash AND provider = :provider AND consumed_at IS NULL AND expires_at > :now
                RETURNING state_hash, provider, nonce, code_verifier, redirect_uri, expires_at, consumed_at
                """).param("hash", stateHash).param("provider", provider.name()).param("now", Timestamp.from(now))
                .query((rs, i) -> new OidcAuthState(rs.getString(1), AuthProvider.valueOf(rs.getString(2)),
                        rs.getString(3), rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant(),
                        rs.getTimestamp(7).toInstant()))
                .optional();
    }

    @Override
    public int deleteExpiredBefore(Instant expiredBefore) {
        return jdbc.sql("DELETE FROM oidc_auth_state WHERE expires_at < :before")
                .param("before", Timestamp.from(expiredBefore)).update();
    }
}
