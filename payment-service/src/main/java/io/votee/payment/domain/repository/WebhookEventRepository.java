package io.votee.payment.domain.repository;

import java.time.Instant;

import io.votee.payment.domain.model.ProviderEvent;

public interface WebhookEventRepository {
    /**
     * Records the event unless this provider already delivered it. Concurrent deliveries of the same
     * event serialize on the primary key, so exactly one caller gets {@code true}.
     */
    boolean insertIfAbsent(String provider, ProviderEvent event, Instant now);
}
