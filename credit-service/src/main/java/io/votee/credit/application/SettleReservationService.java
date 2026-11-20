package io.votee.credit.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

import io.votee.credit.application.port.Clock;
import io.votee.credit.domain.model.LedgerEntry;
import io.votee.credit.domain.model.Reservation;
import io.votee.credit.domain.model.ReservationRef;
import io.votee.credit.domain.model.ReservationState;
import io.votee.credit.domain.model.SettlementOutcome;
import io.votee.credit.domain.repository.CreditAccountRepository;
import io.votee.credit.domain.repository.LedgerRepository;
import io.votee.credit.domain.repository.ReservationRepository;

/**
 * Captures or releases reservations. Every call is idempotent: the state change is a
 * conditional update from RESERVED, so duplicate events and retries settle a reservation at
 * most once.
 */
public class SettleReservationService {
    private static final Logger log = LoggerFactory.getLogger(SettleReservationService.class);

    private final CreditAccountRepository accounts;
    private final ReservationRepository reservations;
    private final LedgerRepository ledger;
    private final Clock clock;

    public SettleReservationService(CreditAccountRepository accounts, ReservationRepository reservations,
                                    LedgerRepository ledger, Clock clock) {
        this.accounts = accounts;
        this.reservations = reservations;
        this.ledger = ledger;
        this.clock = clock;
    }

    /** Captures a reservation once its vote is accepted. */
    @Transactional
    public SettlementOutcome capture(UUID reservationId, String reason) {
        return settle(new ReservationRef.ById(reservationId), ReservationState.CAPTURED, reason);
    }

    /** Releases a reservation whose vote can never be accepted. */
    @Transactional
    public SettlementOutcome release(UUID reservationId, String reason) {
        return settle(new ReservationRef.ById(reservationId), ReservationState.RELEASED, reason);
    }

    /** Releases by Voting Core's reservation key (attempt id). */
    @Transactional
    public SettlementOutcome releaseByKey(UUID reservationKey, String reason) {
        return settle(new ReservationRef.ByKey(reservationKey), ReservationState.RELEASED, reason);
    }

    private SettlementOutcome settle(ReservationRef ref, ReservationState target, String reason) {
        Instant now = clock.now();
        Optional<Reservation> changed = reservations.transitionFromReserved(ref, target, reason, now);
        if (changed.isEmpty()) {
            Optional<ReservationState> current = reservations.find(ref).map(Reservation::state);
            SettlementOutcome outcome = SettlementOutcome.whenNotReserved(current, target);
            if (outcome == SettlementOutcome.CONFLICT) {
                log.error("reservation {} is {} but {} was requested ({})", ref, current.orElseThrow(), target, reason);
            }
            return outcome;
        }
        Reservation r = changed.get();
        LedgerEntry entry = r.settlementEntry(target);
        accounts.applyDeltas(r.accountId(), entry.availableDelta(), entry.reservedDelta(), now);
        ledger.append(entry, now);
        return SettlementOutcome.APPLIED;
    }
}
