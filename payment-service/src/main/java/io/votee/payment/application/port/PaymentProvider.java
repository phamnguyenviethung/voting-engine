package io.votee.payment.application.port;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import io.votee.payment.domain.model.CheckoutInstruction;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.ProviderEvent;
import io.votee.payment.domain.model.ProviderEventType;

/**
 * A payment provider. Implementations: the fake (development) and SePay's sandbox. Several run side by side: an order
 * remembers its provider, and webhooks, reconciliation and refunds go to that one.
 */
public interface PaymentProvider {
    String name();

    /** Whether this provider charges in the currency (ISO 4217); an order in another currency cannot use it. */
    boolean supportsCurrency(String currency);

    /** The ways a buyer can pay through this provider; the first is the default when the buyer does not choose. */
    List<String> methods();

    /** How the buyer pays the order, by {@code order.method()}. Idempotent by order id: the same order always yields the same instruction. */
    CheckoutInstruction checkout(Order order);

    /**
     * Verifies a webhook from its headers (names matched case-insensitively) and raw body, then parses it.
     * Throws InvalidSignatureException or InvalidInputException.
     */
    ProviderEvent parseWebhook(Map<String, String> headers, String body);

    /**
     * The final state of a charge. {@code amount} is what was paid, in the order's minor units; null when the provider
     * does not report one.
     */
    record ChargeStatus(ProviderEventType type, Long amount) {}

    /** What the provider says about a charge now, for reconciliation; empty when it has nothing final to report. */
    Optional<ChargeStatus> status(UUID orderId);
}
