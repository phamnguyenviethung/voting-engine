package io.votee.payment.infrastructure.persistence;

import java.time.Instant;

import org.springframework.stereotype.Component;

import io.votee.payment.application.port.Clock;

@Component
class SystemClock implements Clock {
    @Override
    public Instant now() {
        return Instant.now();
    }
}
