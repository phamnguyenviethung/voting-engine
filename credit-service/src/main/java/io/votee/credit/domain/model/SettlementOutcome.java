package io.votee.credit.domain.model;

import java.util.Optional;

/** Result of a capture or release request. */
public enum SettlementOutcome {
    APPLIED, ALREADY_APPLIED, CONFLICT, NOT_FOUND;

    /**
     * Outcome when the reservation was not in RESERVED. Capture after release (or vice versa)
     * must never happen given Voting Core's terminal attempt states: it is a CONFLICT, surfaced
     * loudly instead of corrupting balances.
     */
    public static SettlementOutcome whenNotReserved(Optional<ReservationState> current, ReservationState target) {
        if (current.isEmpty()) return NOT_FOUND;
        return current.get() == target ? ALREADY_APPLIED : CONFLICT;
    }
}
