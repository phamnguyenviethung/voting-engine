package io.votee.credit.domain.model;

import io.votee.credit.domain.exception.InvalidInputException;

/** Identifies a confirmed payment (the order id); one GRANT and at most one REFUND per reference. */
public record PaymentReference(String value) {
    public PaymentReference {
        if (value == null || value.isBlank()) throw new InvalidInputException("payment_reference is required");
    }

    /** The ledger reference that makes the grant idempotent. */
    public String ledgerReference() {
        return "payment:" + value;
    }

    /** The ledger reference that makes the refund of this payment idempotent. */
    public String refundLedgerReference() {
        return "refund:" + value;
    }
}
