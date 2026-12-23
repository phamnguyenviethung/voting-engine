package io.votee.payment.infrastructure.web;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.votee.payment.application.CampaignProviderService;
import io.votee.payment.domain.model.CheckoutInstruction;
import io.votee.payment.domain.model.Debt;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.PackageOffer;

/** JSON shapes of the payment API (snake_case via the global naming strategy). */
final class PaymentResponses {
    private PaymentResponses() {}

    /** {@code checkout_*} is absent until the provider has been asked how to pay; {@code checkout_fields} is empty for a plain GET. */
    record OrderResponse(UUID orderId, UUID campaignId, UUID packageId, String kind, String provider, String method, String state,
                         long amount, String currency, long credits, long refundedCredits, UUID debtId, String checkoutUrl, String checkoutMethod,
                         Map<String, String> checkoutFields, Instant createdAt) {
        static OrderResponse of(Order o) {
            CheckoutInstruction c = o.checkout();
            return new OrderResponse(o.id(), o.campaignId(), o.packageId(), o.kind().name(), o.provider(), o.method(),
                    o.state().name(), o.amount(), o.currency(), o.credits(), o.refundedCredits(), o.debtId(),
                    c == null ? null : c.url(), c == null ? null : c.method(), c == null ? null : c.fields(), o.createdAt());
        }
    }

    /** {@code nextCursor} is null on the last page. */
    record OrderPage(List<OrderResponse> orders, String nextCursor) {}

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

    /** What a buyer can pay with in a campaign. {@code defaultProvider} is what an order without {@code provider} uses; null when there is none. */
    record PaymentMethodsResponse(String defaultProvider, List<PaymentMethodResponse> providers) {}

    record PaymentMethodResponse(String provider, List<String> methods) {}

    /** An administrator's view of one provider in one campaign; {@code overridden} is false while the campaign follows the deployment. */
    record CampaignProviderResponse(String provider, boolean enabled, boolean overridden, List<String> methods, String updatedBy,
                                    Instant updatedAt) {
        static CampaignProviderResponse of(CampaignProviderService.ProviderView v) {
            return new CampaignProviderResponse(v.provider(), v.enabled(), v.overridden(), v.methods(), v.updatedBy(), v.updatedAt());
        }
    }
}
