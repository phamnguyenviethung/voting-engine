package io.votee.campaign.infrastructure.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import io.votee.campaign.application.port.Clock;

/**
 * The PostgreSQL transaction timestamp: the same clock Voting Core uses for vote acceptance,
 * so both services agree on window boundaries.
 */
@Component
class DbClock implements Clock {
    private final JdbcClient jdbc;

    DbClock(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Instant now() {
        return jdbc.sql("SELECT now()").query(OffsetDateTime.class).single().toInstant();
    }
}
