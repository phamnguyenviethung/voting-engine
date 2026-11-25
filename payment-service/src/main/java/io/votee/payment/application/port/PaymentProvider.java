package io.votee.payment.application.port;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import io.votee.payment.domain.model.CheckoutInstruction;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.ProviderEvent;
import io.votee.payment.domain.model.ProviderEventType;

/** A payment provider (ADR-0011). Implementations: the fake (development) and SePay's sandbox. */
public interface PaymentProvider {
    String name();

    /** How the buyer pays the order. Idempotent by order id: the same order always yields the same instruction. */
    CheckoutInstruction checkout(Order order);

    /**
     * Verifies a webhook from its headers (names matched case-insensitively) and raw body, then parses it.
     * Throws InvalidSignatureException or InvalidInputException.
     */
    ProviderEvent parseWebhook(Map<String, String> headers, String body);

    /** What the provider says about a charge now, for reconciliation; empty when it has nothing final to report. */
    Optional<ProviderEventType> status(UUID orderId);
}
