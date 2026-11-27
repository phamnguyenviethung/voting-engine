package io.votee.identity.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.identity.domain.model.VerificationChallenge;
import io.votee.identity.domain.model.VerificationChannel;
import io.votee.identity.domain.model.VerificationPurpose;
import io.votee.identity.domain.repository.VerificationChallengeRepository;

/** {@code verification_challenge}. */
@Repository
class JdbcVerificationChallengeRepository implements VerificationChallengeRepository {
    private final JdbcClient jdbc;

    JdbcVerificationChallengeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(VerificationChallenge c, Instant now) {
        jdbc.sql("""
                INSERT INTO verification_challenge (id, account_id, purpose, channel, target, code_hash, expires_at, created_at)
                VALUES (:id, :account, :purpose, :channel, :target, :hash, :expires, :now)
                """).param("id", c.id()).param("account", c.accountId()).param("purpose", c.purpose().name())
                .param("channel", c.channel().name()).param("target", c.target()).param("hash", c.codeHash())
                .param("expires", Timestamp.from(c.expiresAt())).param("now", Timestamp.from(now)).update();
    }

    @Override
    public Optional<VerificationChallenge> findLatest(UUID accountId, VerificationPurpose purpose) {
        return jdbc.sql("""
                SELECT id, account_id, purpose, channel, target, code_hash, expires_at, consumed_at FROM verification_challenge
                WHERE account_id = :account AND purpose = :purpose ORDER BY created_at DESC, id DESC LIMIT 1
                """).param("account", accountId).param("purpose", purpose.name())
                .query((rs, i) -> {
                    Timestamp consumed = rs.getTimestamp(8);
                    return new VerificationChallenge(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                            VerificationPurpose.valueOf(rs.getString(3)), VerificationChannel.valueOf(rs.getString(4)),
                            rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant(),
                            consumed == null ? null : consumed.toInstant());
                }).optional();
    }

    @Override
    public Optional<Instant> lastSentAt(UUID accountId, VerificationPurpose purpose) {
        return jdbc.sql("SELECT max(created_at) FROM verification_challenge WHERE account_id = :account AND purpose = :purpose")
                .param("account", accountId).param("purpose", purpose.name())
                .query((rs, i) -> Optional.ofNullable(rs.getTimestamp(1)).map(Timestamp::toInstant)).single();
    }

    @Override
    public int countSentSince(UUID accountId, VerificationPurpose purpose, Instant since) {
        return jdbc.sql("""
                SELECT count(*) FROM verification_challenge
                 WHERE account_id = :account AND purpose = :purpose AND created_at >= :since
                """).param("account", accountId).param("purpose", purpose.name()).param("since", Timestamp.from(since))
                .query(Integer.class).single();
    }

    @Override
    public boolean claimAttempt(UUID id, int maxAttempts, Instant now) {
        return jdbc.sql("""
                UPDATE verification_challenge SET attempts = attempts + 1
                WHERE id = :id AND consumed_at IS NULL AND expires_at > :now AND attempts < :max
                """).param("id", id).param("now", Timestamp.from(now)).param("max", maxAttempts).update() == 1;
    }

    @Override
    public boolean consume(UUID id, Instant now) {
        return jdbc.sql("UPDATE verification_challenge SET consumed_at = :now WHERE id = :id AND consumed_at IS NULL")
                .param("id", id).param("now", Timestamp.from(now)).update() == 1;
    }
}
