package io.votee.campaign.app;

import java.time.Instant;
import java.time.OffsetDateTime;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The PostgreSQL transaction timestamp: the same clock Voting Core uses for vote acceptance,
 * so both services agree on window boundaries.
 */
@Component
public class DbClock {
    private final JdbcClient jdbc;

    DbClock(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Instant now() {
        return jdbc.sql("SELECT now()").query(OffsetDateTime.class).single().toInstant();
    }
}
