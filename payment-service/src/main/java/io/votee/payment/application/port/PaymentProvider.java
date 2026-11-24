package io.votee.payment.application.port;

import java.util.Optional;

import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.ProviderEvent;
import io.votee.payment.domain.model.ProviderEventType;

/** A payment provider (ADR-0011). The first implementation is a fake; a sandbox adapter can follow. */
public interface PaymentProvider {
    String name();

    /** Where the buyer pays. Idempotent by order id. */
    String checkoutUrl(Order order);

    /** Verifies the signature of a webhook and parses it; throws InvalidSignatureException or InvalidInputException. */
    ProviderEvent parseWebhook(String signature, String body);

    /** What the provider says about a charge now, for reconciliation; empty when it has nothing final to report. */
    Optional<ProviderEventType> status(java.util.UUID orderId);
}
