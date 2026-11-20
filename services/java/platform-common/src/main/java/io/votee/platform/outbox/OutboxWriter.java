package io.votee.platform.outbox;

import java.time.Instant;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import io.votee.platform.Uuid7;
import tools.jackson.databind.ObjectMapper;

/**
 * Appends events to the service's {@code outbox_event} table inside the caller's transaction,
 * so an event exists if and only if the business change committed (ADR-0007).
 */
public class OutboxWriter {
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public OutboxWriter(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /** Must be called inside an existing transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID append(String eventType, String aggregateType, String aggregateId, String partitionKey,
                       Object payload, Instant occurredAt) {
        UUID eventId = Uuid7.next();
        jdbc.sql("""
                INSERT INTO outbox_event
                    (event_id, event_type, schema_version, aggregate_type, aggregate_id, partition_key, payload, occurred_at)
                VALUES (:eventId, :eventType, 1, :aggregateType, :aggregateId, :partitionKey, CAST(:payload AS jsonb), :occurredAt)
                """)
                .param("eventId", eventId)
                .param("eventType", eventType)
                .param("aggregateType", aggregateType)
                .param("aggregateId", aggregateId)
                .param("partitionKey", partitionKey)
                .param("payload", mapper.writeValueAsString(payload))
                .param("occurredAt", java.sql.Timestamp.from(occurredAt))
                .update();
        return eventId;
    }
}
