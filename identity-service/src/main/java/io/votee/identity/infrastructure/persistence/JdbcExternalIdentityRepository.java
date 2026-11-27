package io.votee.identity.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.identity.domain.model.AuthProvider;
import io.votee.identity.domain.model.ExternalIdentity;
import io.votee.identity.domain.repository.ExternalIdentityRepository;

/** {@code external_identity}. */
@Repository
class JdbcExternalIdentityRepository implements ExternalIdentityRepository {
    private final JdbcClient jdbc;

    JdbcExternalIdentityRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<ExternalIdentity> find(AuthProvider provider, String providerSubject) {
        return jdbc.sql("""
                SELECT provider, provider_subject, account_id, email, created_at, last_login_at
                  FROM external_identity
                 WHERE provider = :p AND provider_subject = :sub
                """).param("p", provider.name()).param("sub", providerSubject)
                .query((rs, i) -> new ExternalIdentity(AuthProvider.valueOf(rs.getString(1)), rs.getString(2),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getTimestamp(5).toInstant(),
                        rs.getTimestamp(6).toInstant()))
                .optional();
    }

    @Override
    public List<AuthProvider> findProvidersByAccount(UUID accountId) {
        return jdbc.sql("SELECT provider FROM external_identity WHERE account_id = :id ORDER BY provider")
                .param("id", accountId)
                .query((rs, i) -> AuthProvider.valueOf(rs.getString(1)))
                .list();
    }

    @Override
    public boolean insertIfAbsent(ExternalIdentity id) {
        return jdbc.sql("""
                INSERT INTO external_identity (provider, provider_subject, account_id, email, created_at, last_login_at)
                VALUES (:p, :sub, :account, :email, :created, :lastLogin)
                ON CONFLICT DO NOTHING
                """).param("p", id.provider().name()).param("sub", id.providerSubject()).param("account", id.accountId())
                .param("email", id.email()).param("created", Timestamp.from(id.createdAt()))
                .param("lastLogin", Timestamp.from(id.lastLoginAt())).update() == 1;
    }

    @Override
    public void touchLastLogin(AuthProvider provider, String providerSubject, String email, Instant now) {
        jdbc.sql("""
                UPDATE external_identity SET email = :email, last_login_at = :now
                 WHERE provider = :p AND provider_subject = :sub
                """).param("email", email).param("now", Timestamp.from(now))
                .param("p", provider.name()).param("sub", providerSubject).update();
    }

    @Override
    public boolean deleteByAccountAndProvider(UUID accountId, AuthProvider provider) {
        return jdbc.sql("DELETE FROM external_identity WHERE account_id = :account AND provider = :p")
                .param("account", accountId).param("p", provider.name()).update() > 0;
    }
}
