package io.votee.identity.infrastructure.persistence;

import java.time.LocalDate;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.identity.domain.repository.VerificationSendRepository;

/** {@code verification_send_usage}: the conditional upsert also used for quota counters, never a count followed by an insert. */
@Repository
class JdbcVerificationSendRepository implements VerificationSendRepository {
    private final JdbcClient jdbc;

    JdbcVerificationSendRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean claim(String scopeKey, LocalDate day, int limit) {
        if (limit < 1) return false;
        return jdbc.sql("""
                INSERT INTO verification_send_usage (scope_key, day, used) VALUES (:scope, :day, 1)
                ON CONFLICT (scope_key, day) DO UPDATE SET used = verification_send_usage.used + 1
                 WHERE verification_send_usage.used + 1 <= :limit
                """).param("scope", scopeKey).param("day", day).param("limit", limit).update() == 1;
    }
}
