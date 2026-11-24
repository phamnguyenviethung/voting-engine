package io.votee.payment.infrastructure.web;

import java.time.Instant;
import java.util.UUID;

import io.votee.payment.domain.model.Debt;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.PackageOffer;

/** JSON shapes of the payment API (snake_case via the global naming strategy). */
final class PaymentResponses {
    private PaymentResponses() {}

    record OrderResponse(UUID orderId, UUID campaignId, UUID packageId, String kind, String state, long amount, String currency,
                         long credits, long refundedCredits, UUID debtId, String checkoutUrl, Instant createdAt) {
        static OrderResponse of(Order o) {
            return new OrderResponse(o.id(), o.campaignId(), o.packageId(), o.kind().name(), o.state().name(), o.amount(),
                    o.currency(), o.credits(), o.refundedCredits(), o.debtId(), o.checkoutUrl(), o.createdAt());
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
