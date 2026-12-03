package io.votee.payment.application;

import java.util.Map;

import io.votee.payment.application.port.PaymentProvider;
import io.votee.payment.domain.model.ProviderEvent;

/**
 * Webhook intake: pick the provider, verify its request (nothing is trusted before that), then apply
 * the event. Which campaigns accept a provider is irrelevant here: money already in flight must always be confirmed. Deliberately not transactional itself: {@link ProviderEventService#handle} is.
 */
public class WebhookService {
    private final PaymentProviders providers;
    private final ProviderEventService events;

    public WebhookService(PaymentProviders providers, ProviderEventService events) {
        this.providers = providers;
        this.events = events;
    }

    public ProviderEventService.Outcome receive(String providerName, Map<String, String> headers, String body) {
        PaymentProvider provider = providers.get(providerName);
        ProviderEvent event = provider.parseWebhook(headers, body);
        return events.handle(provider.name(), event);
    }
}
