package io.votee.credit.app;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Handles reservations whose TTL expired without a capture or release. It never releases on
 * its own: it asks Voting Core, which either reports a definitive outcome or (for an attempt
 * that is old enough) atomically abandons it first. Any doubt — PENDING, an error, Voting Core
 * unreachable — keeps the credit reserved and asks again later.
 */
@Component
public class ReservationExpiryJob {
    private static final Logger log = LoggerFactory.getLogger(ReservationExpiryJob.class);

    private final CreditService credit;
    private final ResolutionClient resolutions;
    private final CreditProperties props;
    private final boolean enabled;

    ReservationExpiryJob(CreditService credit, ResolutionClient resolutions, CreditProperties props,
                         @Value("${votee.credit.expiry-enabled:true}") boolean enabled) {
        this.credit = credit;
        this.resolutions = resolutions;
        this.props = props;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${votee.credit.expiry-interval:5s}")
    void tick() {
        if (enabled) {
            run();
        }
    }

    /** One pass over due reservations; returns how many were checked. */
    public int run() {
        int handled = 0;
        for (var r : credit.claimDue(50, props.recheckDelay())) {
            try {
                var res = resolutions.resolve(r.reservationKey());
                switch (res.outcome()) {
                    case "CAPTURE" -> credit.capture(r.reservationId(), "resolved: " + res.reason());
                    case "RELEASE" -> credit.release(r.reservationId(), "resolved: " + res.reason());
                    default -> log.info("reservation {} still pending ({}); checking again later", r.reservationId(), res.reason());
                }
                handled++;
            } catch (RuntimeException e) {
                log.warn("could not resolve reservation {}; keeping it reserved", r.reservationId(), e);
            }
        }
        return handled;
    }
}
