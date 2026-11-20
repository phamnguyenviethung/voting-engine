package io.votee.credit.application.port;

import java.time.Instant;

/** The authoritative clock (the database transaction time in production). */
public interface Clock {
    Instant now();
}
