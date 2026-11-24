package io.votee.payment.application.port;

import java.time.Instant;

import io.votee.payment.domain.model.Order;

public interface PaymentEventPublisher {
    /** Writes {@code payment.PaymentConfirmed} to the outbox in the caller's transaction. */
    void paymentConfirmed(Order order, Instant at);
}
