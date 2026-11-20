package io.votee.credit.infrastructure.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import io.votee.credit.application.port.Clock;

/** The PostgreSQL transaction timestamp. */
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
