package io.votee.payment.application.port;

import java.time.Instant;

public interface Clock {
    Instant now();
}
