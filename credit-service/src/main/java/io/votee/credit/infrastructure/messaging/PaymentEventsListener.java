package io.votee.credit.infrastructure.messaging;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import io.votee.credit.application.GrantCreditService;
import io.votee.credit.domain.exception.CreditException;
import io.votee.platform.events.EventEnvelope;
import io.votee.platform.events.EventReader;
import io.votee.platform.events.PoisonEventException;

/**
 * Inbound adapter: the only way credit is created (ADR-0011, ADR-0012). payment.PaymentConfirmed →
 * GRANT to (account, campaign) with reference {@code payment:<order_id>}. The ledger's unique
 * (entry_type, reference) makes at-least-once delivery safe: a redelivered event is a no-op.
 * Contract: contracts/events/payment.PaymentConfirmed.v1.schema.json.
 */
@Component
class PaymentEventsListener {
    private static final Logger log = LoggerFactory.getLogger(PaymentEventsListener.class);

    record PaymentConfirmed(String orderId, String accountId, UUID campaignId, long credits, long amount, String currency) {}

    private final EventReader reader;
    private final GrantCreditService grants;

    PaymentEventsListener(EventReader reader, GrantCreditService grants) {
        this.reader = reader;
        this.grants = grants;
    }

    @KafkaListener(topics = "${votee.credit.payment-events-topic}", groupId = "votee-credit-service-payments")
    void onPaymentEvent(String value) {
        EventEnvelope env = reader.envelope(value);
        if (!"payment.PaymentConfirmed".equals(env.eventType())) return;
        PaymentConfirmed e = reader.payload(env, 1, PaymentConfirmed.class);
        if (e.orderId() == null || e.accountId() == null || e.campaignId() == null) {
            throw new PoisonEventException("PaymentConfirmed without order, account or campaign");
        }
        try {
            grants.grant(e.accountId(), e.campaignId(), e.credits(), e.orderId());
        } catch (CreditException | IllegalArgumentException ex) {
            // Retrying cannot fix an invalid amount or an order id already used for different credit.
            throw new PoisonEventException("PaymentConfirmed for order " + e.orderId() + " cannot be applied: " + ex.getMessage(), ex);
        }
        log.debug("granted {} credits to {} in campaign {} for order {}", e.credits(), e.accountId(), e.campaignId(), e.orderId());
    }
}
