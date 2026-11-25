package io.votee.payment.infrastructure.web;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import io.votee.payment.domain.model.CheckoutInstruction;
import io.votee.payment.domain.model.Debt;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.PackageOffer;

/** JSON shapes of the payment API (snake_case via the global naming strategy). */
final class PaymentResponses {
    private PaymentResponses() {}

    /** {@code checkout_*} is absent until the provider has been asked how to pay; {@code checkout_fields} is empty for a plain GET. */
    record OrderResponse(UUID orderId, UUID campaignId, UUID packageId, String kind, String state, long amount, String currency,
                         long credits, long refundedCredits, UUID debtId, String checkoutUrl, String checkoutMethod,
                         Map<String, String> checkoutFields, Instant createdAt) {
        static OrderResponse of(Order o) {
            CheckoutInstruction c = o.checkout();
            return new OrderResponse(o.id(), o.campaignId(), o.packageId(), o.kind().name(), o.state().name(), o.amount(),
                    o.currency(), o.credits(), o.refundedCredits(), o.debtId(),
                    c == null ? null : c.url(), c == null ? null : c.method(), c == null ? null : c.fields(), o.createdAt());
        }
    }

    record DebtResponse(UUID debtId, UUID campaignId, UUID orderId, long amount, String currency, String state, Instant createdAt) {
        static DebtResponse of(Debt d) {
            return new DebtResponse(d.id(), d.campaignId(), d.orderId(), d.amount(), d.currency(), d.state().name(), d.createdAt());
        }
    }

    record PackageResponse(UUID packageId, String name, long price, String currency, long credits) {
        static PackageResponse of(PackageOffer p) {
            return new PackageResponse(p.packageId(), p.name(), p.price(), p.currency(), p.credits());
        }
    }
}
