package io.votee.payment.infrastructure.messaging;

import java.time.Instant;

import org.springframework.stereotype.Component;

import io.votee.payment.application.port.PaymentEventPublisher;
import io.votee.payment.domain.model.Order;
import io.votee.platform.outbox.OutboxWriter;

/**
 * Writes {@code payment.PaymentConfirmed} to the outbox in the caller's transaction (ADR-0007), so the
 * event exists if and only if the order became PAID. Contract: contracts/events/payment.PaymentConfirmed.v1.schema.json.
 */
@Component
class OutboxPaymentEventPublisher implements PaymentEventPublisher {
    static final String PAYMENT_CONFIRMED = "payment.PaymentConfirmed";

    /** snake_case on the wire through the service's naming strategy. */
    record PaymentConfirmed(String orderId, String accountId, String campaignId, long credits, long amount, String currency) {}

    private final OutboxWriter outbox;

    OutboxPaymentEventPublisher(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    @Override
    public void paymentConfirmed(Order o, Instant at) {
        var payload = new PaymentConfirmed(o.id().toString(), o.accountId(), o.campaignId().toString(), o.credits(), o.amount(), o.currency());
        // keyed by campaign: all payments of a campaign stay in order on one partition
        outbox.append(PAYMENT_CONFIRMED, "order", o.id().toString(), o.campaignId().toString(), payload, at);
    }
}
