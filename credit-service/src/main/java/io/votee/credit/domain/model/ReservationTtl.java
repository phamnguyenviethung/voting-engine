package io.votee.credit.domain.model;

import java.time.Duration;

/**
 * How long a reservation is held before the expiry check asks Voting Core about it.
 * Unset (≤ 0) means the default; any value is clamped to [MIN, MAX].
 */
public record ReservationTtl(Duration value) {
    public static final long DEFAULT_SECONDS = 600;
    public static final long MIN_SECONDS = 30;
    public static final long MAX_SECONDS = 3600;

    public static ReservationTtl ofRequestedSeconds(long seconds) {
        long s = seconds <= 0 ? DEFAULT_SECONDS : seconds;
        return new ReservationTtl(Duration.ofSeconds(Math.clamp(s, MIN_SECONDS, MAX_SECONDS)));
    }
}
