package io.votee.payment.domain.exception;

import java.util.UUID;

/** A chargeback debt is open for this account and campaign: no purchases until it is settled. */
public class PurchaseBlockedException extends PaymentException {
    private final UUID debtId;
    private final long amount;
    private final String currency;

    public PurchaseBlockedException(UUID debtId, long amount, String currency) {
        super("purchases are blocked in this campaign until the open debt of " + amount + " " + currency + " is settled");
        this.debtId = debtId;
        this.amount = amount;
        this.currency = currency;
    }

    public UUID debtId() {
        return debtId;
    }

    public long amount() {
        return amount;
    }

    public String currency() {
        return currency;
    }
}
