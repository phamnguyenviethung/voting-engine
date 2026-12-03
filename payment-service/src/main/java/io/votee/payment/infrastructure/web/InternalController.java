package io.votee.payment.infrastructure.web;

import java.util.UUID;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.votee.payment.application.RefundOrderService;
import io.votee.payment.application.WebhookService;
import io.votee.payment.domain.model.ProviderEventType;
import io.votee.payment.infrastructure.provider.FakePaymentProvider;

/** Operator API. /internal/** carries no authentication and must only be reachable from inside the deployment network. */
@RestController
class InternalController {
    private final RefundOrderService refunds;

    InternalController(RefundOrderService refunds) {
        this.refunds = refunds;
    }

    @PostMapping("/internal/v1/orders/{orderId}/refund")
    PaymentResponses.OrderResponse refund(@PathVariable UUID orderId) {
        return PaymentResponses.OrderResponse.of(refunds.refund(orderId));
    }

    /**
     * Plays the provider for development: records what happened to the charge and delivers the signed
     * webhook to this service's own intake. Only exists while the fake is an enabled provider and
     * {@code votee.payment.fake-provider-enabled} is true.
     */
    @RestController
    @io.votee.payment.infrastructure.config.ConditionalOnPaymentProvider(FakePaymentProvider.NAME)
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "votee.payment.fake-provider-enabled", havingValue = "true")
    static class FakeProviderController {
        private final FakePaymentProvider provider;
        private final WebhookService webhooks;

        FakeProviderController(FakePaymentProvider provider, WebhookService webhooks) {
            this.provider = provider;
            this.webhooks = webhooks;
        }

        @PostMapping("/internal/v1/fake-provider/orders/{orderId}/{event}")
        java.util.Map<String, String> deliver(@PathVariable UUID orderId, @PathVariable String event,
                                              @RequestParam(required = false) String eventId) {
            ProviderEventType type = switch (event) {
                case "succeed" -> ProviderEventType.SUCCEEDED;
                case "fail" -> ProviderEventType.FAILED;
                case "dispute" -> ProviderEventType.DISPUTED;
                default -> throw new io.votee.payment.domain.exception.InvalidInputException("event must be succeed, fail or dispute");
            };
            String body = provider.simulate(orderId, type, eventId == null ? UUID.randomUUID().toString() : eventId);
            var headers = java.util.Map.of(FakePaymentProvider.SIGNATURE_HEADER, provider.sign(body));
            return java.util.Map.of("status", webhooks.receive(FakePaymentProvider.NAME, headers, body).name().toLowerCase());
        }
    }
}
