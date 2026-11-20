package io.votee.credit.domain.model;

/**
 * A balance change. Every change to {@code available}/{@code reserved} has exactly one entry,
 * unique by (type, reference), so the invariant available = Σ availableDelta and
 * reserved = Σ reservedDelta holds per account. The factories are the single source of truth
 * for each operation's deltas.
 */
public record LedgerEntry(AccountId accountId, LedgerEntryType type, long availableDelta, long reservedDelta,
                          String reference) {

    public static LedgerEntry grant(AccountId account, CreditAmount amount, PaymentReference payment) {
        return new LedgerEntry(account, LedgerEntryType.GRANT, amount.value(), 0, payment.ledgerReference());
    }

    static LedgerEntry reserve(Reservation r) {
        long a = r.amount().value();
        return new LedgerEntry(r.accountId(), LedgerEntryType.RESERVE, -a, a, r.reservationId().toString());
    }

    static LedgerEntry capture(Reservation r) {
        return new LedgerEntry(r.accountId(), LedgerEntryType.CAPTURE, 0, -r.amount().value(), r.reservationId().toString());
    }

    static LedgerEntry release(Reservation r) {
        long a = r.amount().value();
        return new LedgerEntry(r.accountId(), LedgerEntryType.RELEASE, a, -a, r.reservationId().toString());
    }

    /** For a repeated grant reference: true if it is the same grant (a retry), false if the reference was reused. */
    public boolean sameGrantAs(LedgerEntry other) {
        return type == other.type && accountId.equals(other.accountId) && availableDelta == other.availableDelta;
    }
}
