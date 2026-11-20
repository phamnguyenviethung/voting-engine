package io.votee.credit.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import io.votee.credit.domain.model.Reservation;
import io.votee.credit.domain.model.ReservationRef;
import io.votee.credit.domain.model.ReservationState;

public interface ReservationRepository {

    /**
     * Inserts the reservation unless its key exists. Concurrent inserts with the same key wait
     * on the unique index, so exactly one wins. Returns false if the key already existed.
     */
    boolean insertIfAbsent(Reservation reservation, Instant now);

    Optional<Reservation> find(ReservationRef ref);

    /**
     * Atomically moves a RESERVED reservation to {@code target}. Returns the reservation if this
     * call made the change, empty if it was not RESERVED (or does not exist).
     */
    Optional<Reservation> transitionFromReserved(ReservationRef ref, ReservationState target, String reason, Instant now);

    /**
     * Claims up to {@code limit} RESERVED reservations whose check is due, pushing their next
     * check to {@code nextCheckAt} so other instances skip them ({@code SKIP LOCKED}).
     */
    List<Reservation> claimDue(int limit, Instant now, Instant nextCheckAt);
}
