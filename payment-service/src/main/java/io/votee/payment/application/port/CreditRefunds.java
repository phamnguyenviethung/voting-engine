package io.votee.payment.application.port;

/** Asks credit-service to take back the unspent credit of an order. Idempotent by order id. */
public interface CreditRefunds {
    record Result(long granted, long refunded) {}

    /** Throws GrantPendingException while credit-service has not yet applied the order's grant. */
    Result refund(java.util.UUID orderId);
}
