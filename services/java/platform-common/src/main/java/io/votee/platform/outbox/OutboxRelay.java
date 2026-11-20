package io.votee.platform.outbox;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import io.votee.platform.events.EventEnvelope;
import tools.jackson.databind.ObjectMapper;

/**
 * Publishes outbox rows to Kafka with at-least-once semantics (same algorithm as the Go relay):
 * lock a batch with {@code FOR UPDATE SKIP LOCKED}, produce, wait for every acknowledgement,
 * mark published, commit. A crash after the acknowledgement re-publishes the batch.
 */
public class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper mapper;
    private final OutboxProperties props;

    public OutboxRelay(JdbcClient jdbc, TransactionTemplate tx, KafkaTemplate<String, String> kafka,
                       ObjectMapper mapper, OutboxProperties props) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.kafka = kafka;
        this.mapper = mapper;
        this.props = props;
    }

    private record Row(long id, UUID eventId, String eventType, int schemaVersion, String aggregateId,
                       String partitionKey, String payload, Instant occurredAt) {
    }

    /** Publishes one batch and returns the number of rows published. */
    public int publishBatch() {
        Integer n = tx.execute(status -> {
            List<Row> rows = jdbc.sql("""
                    SELECT id, event_id, event_type, schema_version, aggregate_id, partition_key, payload::text AS payload, occurred_at
                      FROM outbox_event
                     WHERE published_at IS NULL
                     ORDER BY id
                     LIMIT :limit
                       FOR UPDATE SKIP LOCKED
                    """)
                    .param("limit", props.batchSize())
                    .query((rs, i) -> new Row(rs.getLong("id"), rs.getObject("event_id", UUID.class),
                            rs.getString("event_type"), rs.getInt("schema_version"), rs.getString("aggregate_id"),
                            rs.getString("partition_key"), rs.getString("payload"),
                            rs.getTimestamp("occurred_at").toInstant()))
                    .list();
            if (rows.isEmpty()) {
                return 0;
            }
            List<CompletableFuture<?>> acks = new ArrayList<>(rows.size());
            for (Row row : rows) {
                acks.add(kafka.send(toRecord(row)));
            }
            try {
                CompletableFuture.allOf(acks.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException("publish " + rows.size() + " outbox events", e);
            }
            jdbc.sql("UPDATE outbox_event SET published_at = now() WHERE id = ANY(:ids)")
                    .param("ids", rows.stream().map(Row::id).toArray(Long[]::new))
                    .update();
            return rows.size();
        });
        return n == null ? 0 : n;
    }

    private ProducerRecord<String, String> toRecord(Row row) {
        String topic = props.routes().get(row.eventType());
        if (topic == null) {
            // Fail loudly: skipping would lose events.
            throw new IllegalStateException("no topic configured for event type " + row.eventType());
        }
        var envelope = new EventEnvelope(row.eventId(), row.eventType(), row.schemaVersion(), row.aggregateId(),
                row.occurredAt(), null, mapper.readTree(row.payload()));
        var record = new ProducerRecord<>(topic, row.partitionKey(), mapper.writeValueAsString(envelope));
        record.headers().add("event_id", row.eventId().toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add("event_type", row.eventType().getBytes(StandardCharsets.UTF_8));
        return record;
    }

    /** Drains the outbox; called on a fixed delay when the relay is enabled. */
    public void drain() {
        try {
            while (publishBatch() == props.batchSize()) {
                // keep going while batches are full
            }
        } catch (RuntimeException e) {
            log.error("outbox relay pass failed; rows stay unpublished and are retried", e);
        }
    }
}
