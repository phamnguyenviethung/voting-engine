package io.votee.credit.domain.model;

/**
 * A balance change. Every change to {@code available}/{@code reserved} has exactly one entry,
 * unique by (type, reference), so the invariant available = Σ availableDelta and
 * reserved = Σ reservedDelta holds per balance (account, campaign). The factories are the
 * single source of truth for each operation's deltas.
 */
public record LedgerEntry(BalanceKey key, LedgerEntryType type, long availableDelta, long reservedDelta,
                          String reference) {

    public static LedgerEntry grant(BalanceKey key, CreditAmount amount, PaymentReference payment) {
        return new LedgerEntry(key, LedgerEntryType.GRANT, amount.value(), 0, payment.ledgerReference());
    }

    /**
     * Takes back unspent credit of a paid order. {@code refunded} may be 0 (everything was spent):
     * the entry still records that the order's one refund has been decided.
     */
    public static LedgerEntry refund(BalanceKey key, long refunded, PaymentReference payment) {
        if (refunded < 0) throw new IllegalArgumentException("refunded must be >= 0");
        return new LedgerEntry(key, LedgerEntryType.REFUND, -refunded, 0, payment.refundLedgerReference());
    }

    static LedgerEntry reserve(Reservation r) {
        long a = r.amount().value();
        return new LedgerEntry(r.key(), LedgerEntryType.RESERVE, -a, a, r.reservationId().toString());
    }

    static LedgerEntry capture(Reservation r) {
        return new LedgerEntry(r.key(), LedgerEntryType.CAPTURE, 0, -r.amount().value(), r.reservationId().toString());
    }

    static LedgerEntry release(Reservation r) {
        long a = r.amount().value();
        return new LedgerEntry(r.key(), LedgerEntryType.RELEASE, a, -a, r.reservationId().toString());
    }

    public AccountId accountId() {
        return key.accountId();
    }

    public CampaignId campaignId() {
        return key.campaignId();
    }

    /** For a repeated grant reference: true if it is the same grant (a retry), false if the reference was reused. */
    public boolean sameGrantAs(LedgerEntry other) {
        return type == other.type && key.equals(other.key) && availableDelta == other.availableDelta;
    }
}
