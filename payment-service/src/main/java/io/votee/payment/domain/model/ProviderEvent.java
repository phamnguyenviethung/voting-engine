package io.votee.payment.domain.model;

import java.time.Instant;
import java.util.UUID;

/** A verified provider notification; {@code eventId} is unique per provider and makes delivery idempotent. */
public record ProviderEvent(String eventId, ProviderEventType type, UUID orderId, Instant occurredAt) {
}
