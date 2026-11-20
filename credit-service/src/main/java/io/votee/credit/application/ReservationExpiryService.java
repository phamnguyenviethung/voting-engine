package io.votee.credit.application;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.votee.credit.application.port.AttemptResolutionPort;
import io.votee.credit.application.port.Clock;
import io.votee.credit.domain.model.Reservation;
import io.votee.credit.domain.repository.ReservationRepository;

/**
 * Handles reservations whose TTL expired without a capture or release. It never releases on
 * its own: it asks Voting Core, which either reports a definitive outcome or (for an attempt
 * that is old enough) atomically abandons it first. Any doubt — PENDING, an error, Voting Core
 * unreachable — keeps the credit reserved and asks again later.
 */
public class ReservationExpiryService {
    private static final Logger log = LoggerFactory.getLogger(ReservationExpiryService.class);
    static final int BATCH_SIZE = 50;

    private final ReservationRepository reservations;
    private final SettleReservationService settlements;
    private final AttemptResolutionPort resolutions;
    private final Clock clock;
    private final Duration recheckDelay;

    public ReservationExpiryService(ReservationRepository reservations, SettleReservationService settlements,
                                    AttemptResolutionPort resolutions, Clock clock, Duration recheckDelay) {
        this.reservations = reservations;
        this.settlements = settlements;
        this.resolutions = resolutions;
        this.clock = clock;
        this.recheckDelay = recheckDelay;
    }

    /**
     * One pass over due reservations; returns how many were checked. Deliberately not
     * transactional: claiming is one atomic statement, each settlement is its own transaction,
     * and no transaction is held open across the calls to Voting Core.
     */
    public int run() {
        Instant now = clock.now();
        List<Reservation> due = reservations.claimDue(BATCH_SIZE, now, now.plus(recheckDelay));
        int handled = 0;
        for (Reservation r : due) {
            try {
                var res = resolutions.resolve(r.reservationKey());
                switch (res.outcome()) {
                    case CAPTURE -> settlements.capture(r.reservationId(), "resolved: " + res.reason());
                    case RELEASE -> settlements.release(r.reservationId(), "resolved: " + res.reason());
                    case PENDING -> log.info("reservation {} still pending ({}); checking again later", r.reservationId(), res.reason());
                }
                handled++;
            } catch (RuntimeException e) {
                log.warn("could not resolve reservation {}; keeping it reserved", r.reservationId(), e);
            }
        }
        return handled;
    }
}
