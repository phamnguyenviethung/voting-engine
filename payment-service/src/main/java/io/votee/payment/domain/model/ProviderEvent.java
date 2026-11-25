package io.votee.payment.domain.model;

import java.time.Instant;
import java.util.UUID;

/**
 * A verified provider notification; {@code eventId} is unique per provider and makes delivery idempotent.
 * {@code amount} is in the order's minor units when the provider reports one, null otherwise.
 */
public record ProviderEvent(String eventId, ProviderEventType type, UUID orderId, Long amount, Instant occurredAt) {
}
