package io.votee.platform.events;

import java.time.Instant;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

/**
 * Envelope of every event on Kafka (contracts/events/envelope.schema.json). Serialized in
 * snake_case by the services' JSON mapper.
 */
public record EventEnvelope(
        UUID eventId,
        String eventType,
        int schemaVersion,
        String aggregateId,
        Instant occurredAt,
        String traceId,
        JsonNode payload) {
}
