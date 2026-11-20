package io.votee.credit.infrastructure.scheduling;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.votee.credit.application.ReservationExpiryService;

/** Triggers the reservation expiry check on a fixed delay (votee.credit.expiry-enabled). */
@Component
class ReservationExpiryJob {
    private final ReservationExpiryService expiry;
    private final boolean enabled;

    ReservationExpiryJob(ReservationExpiryService expiry, @Value("${votee.credit.expiry-enabled:true}") boolean enabled) {
        this.expiry = expiry;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${votee.credit.expiry-interval:5s}")
    void tick() {
        if (enabled) {
            expiry.run();
        }
    }
}
