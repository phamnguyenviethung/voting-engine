package io.votee.payment.application;

import java.util.List;
import java.util.Map;

import io.votee.payment.application.port.PaymentProvider;
import io.votee.payment.domain.exception.UnknownProviderException;
import io.votee.payment.domain.model.ProviderEvent;

/**
 * Webhook intake: pick the provider, verify its request (nothing is trusted before that), then apply
 * the event. Deliberately not transactional itself: {@link ProviderEventService#handle} is.
 */
public class WebhookService {
    private final List<PaymentProvider> providers;
    private final ProviderEventService events;

    public WebhookService(List<PaymentProvider> providers, ProviderEventService events) {
        this.providers = List.copyOf(providers);
        this.events = events;
    }

    public ProviderEventService.Outcome receive(String providerName, Map<String, String> headers, String body) {
        PaymentProvider provider = providers.stream().filter(p -> p.name().equals(providerName)).findFirst()
                .orElseThrow(() -> new UnknownProviderException("no payment provider named " + providerName));
        ProviderEvent event = provider.parseWebhook(headers, body);
        return events.handle(provider.name(), event);
    }
}
