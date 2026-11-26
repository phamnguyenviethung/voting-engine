package io.votee.platform.outbox;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Deletes outbox rows that were published more than the retention period ago (ADR-0007), the same job as
 * {@code voting-worker outbox-cleanup}. Kafka holds the published events; the row only has to outlast an operator's wish to
 * inspect it. Rows the relay has not published are never touched. Deletes in small batches so no pass holds many locks.
 */
public class OutboxCleanup {
    private static final Logger log = LoggerFactory.getLogger(OutboxCleanup.class);

    static final int BATCH_SIZE = 1000;

    private final JdbcClient jdbc;
    private final Duration retention;

    public OutboxCleanup(JdbcClient jdbc, Duration retention) {
        if (retention == null || retention.isZero() || retention.isNegative()) {
            throw new IllegalArgumentException("outbox retention must be positive");
        }
        this.jdbc = jdbc;
        this.retention = retention;
    }

    /** Deletes expired rows and returns how many were removed. */
    public long run() {
        long total = 0;
        int deleted;
        do {
            deleted = jdbc.sql("""
                    DELETE FROM outbox_event
                     WHERE id IN (
                           SELECT id FROM outbox_event
                            WHERE published_at IS NOT NULL AND published_at < now() - make_interval(secs => :secs)
                            ORDER BY published_at
                            LIMIT :limit
                              FOR UPDATE SKIP LOCKED)
                    """)
                    .param("secs", (double) retention.toSeconds())
                    .param("limit", BATCH_SIZE)
                    .update();
            total += deleted;
        } while (deleted == BATCH_SIZE);
        return total;
    }

    /** Scheduled entry point: a failed pass is logged and retried at the next tick. */
    public void runSafely() {
        try {
            long n = run();
            if (n > 0) {
                log.info("outbox cleanup deleted {} published rows", n);
            }
        } catch (RuntimeException e) {
            log.error("outbox cleanup pass failed; it is retried at the next tick", e);
        }
    }
}
