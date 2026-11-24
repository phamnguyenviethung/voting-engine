package io.votee.identity.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.identity.domain.model.GuestId;
import io.votee.identity.domain.repository.GuestRepository;

/** {@code guest}. */
@Repository
class JdbcGuestRepository implements GuestRepository {
    private final JdbcClient jdbc;

    JdbcGuestRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(GuestId id, Instant now) {
        jdbc.sql("INSERT INTO guest (id, created_at, last_seen_at) VALUES (:id, :now, :now)")
                .param("id", id.value()).param("now", Timestamp.from(now)).update();
    }

    @Override
    public boolean touch(GuestId id, Instant now) {
        return jdbc.sql("UPDATE guest SET last_seen_at = :now WHERE id = :id")
                .param("id", id.value()).param("now", Timestamp.from(now)).update() == 1;
    }
}
