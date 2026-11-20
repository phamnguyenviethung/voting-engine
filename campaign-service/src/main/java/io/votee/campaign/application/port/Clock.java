package io.votee.campaign.application.port;

import java.time.Instant;

/** The authoritative clock for lifecycle decisions (the database clock in production, ADR-0005). */
public interface Clock {
    Instant now();
}
