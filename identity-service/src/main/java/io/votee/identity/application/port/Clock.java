package io.votee.identity.application.port;

import java.time.Instant;

/** Wall-clock time: token lifetimes are checked by other services against their own clocks. */
public interface Clock {
    Instant now();
}
