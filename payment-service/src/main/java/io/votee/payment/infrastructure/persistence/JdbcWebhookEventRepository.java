package io.votee.payment.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.payment.domain.model.ProviderEvent;
import io.votee.payment.domain.repository.WebhookEventRepository;

/** {@code webhook_event}: the primary key (provider, event_id) is what makes delivery idempotent. */
@Repository
class JdbcWebhookEventRepository implements WebhookEventRepository {
    private final JdbcClient jdbc;

    JdbcWebhookEventRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertIfAbsent(String provider, ProviderEvent e, Instant now) {
        return jdbc.sql("""
                INSERT INTO webhook_event (provider, event_id, order_id, event_type, occurred_at, received_at)
                VALUES (:provider, :event, :order, :type, :occurred, :now)
                ON CONFLICT (provider, event_id) DO NOTHING
                """).param("provider", provider).param("event", e.eventId()).param("order", e.orderId())
                .param("type", e.type().name()).param("occurred", Timestamp.from(e.occurredAt()))
                .param("now", Timestamp.from(now)).update() == 1;
    }
}
