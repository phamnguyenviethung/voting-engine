package io.votee.credit.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import io.votee.credit.domain.exception.InvalidInputException;

/**
 * Credit held for one paid vote attempt (ADR-0006). Idempotent by {@code reservationKey}: the
 * same key must always carry the same account and amount.
 *
 * <p>State changes are not applied in memory: concurrent capture/release requests are arbitrated
 * by an atomic conditional update in the repository. This class decides what a legal change
 * looks like (target states, the resulting ledger entry); the repository makes it atomic.
 */
public record Reservation(UUID reservationId, UUID reservationKey, AccountId accountId, CreditAmount amount,
                          ReservationState state, Instant expiresAt) {

    public Reservation {
        Objects.requireNonNull(reservationId);
        if (reservationKey == null) throw new InvalidInputException("reservation_key is required");
        Objects.requireNonNull(accountId);
        Objects.requireNonNull(amount);
        Objects.requireNonNull(state);
        Objects.requireNonNull(expiresAt);
    }

    public static Reservation open(UUID reservationId, UUID reservationKey, AccountId accountId, CreditAmount amount,
                                   ReservationTtl ttl, Instant now) {
        return new Reservation(reservationId, reservationKey, accountId, amount, ReservationState.RESERVED,
                now.plus(ttl.value()));
    }

    /** True if a retry with this reservation's key asks for the same thing. */
    public boolean sameRequestAs(AccountId account, CreditAmount requested) {
        return accountId.equals(account) && amount.equals(requested);
    }

    /** The ledger entry that moves credit from available to reserved. */
    public LedgerEntry reserveEntry() {
        return LedgerEntry.reserve(this);
    }

    /** The ledger entry for settling this reservation into {@code target}. */
    public LedgerEntry settlementEntry(ReservationState target) {
        return switch (target) {
            case CAPTURED -> LedgerEntry.capture(this);
            case RELEASED -> LedgerEntry.release(this);
            case RESERVED -> throw new IllegalArgumentException("RESERVED is not a settlement");
        };
    }
}
