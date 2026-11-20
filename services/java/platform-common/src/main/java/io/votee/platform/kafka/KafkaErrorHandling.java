package io.votee.platform.kafka;

import org.apache.kafka.common.TopicPartition;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

import io.votee.platform.events.PoisonEventException;

/** Consumer error policy shared with the Go consumers. */
public final class KafkaErrorHandling {
    public static final String DLQ_SUFFIX = ".dlq";

    private KafkaErrorHandling() {}

    /**
     * Poison events go straight to {@code <topic>.dlq}. Every other failure is treated as
     * transient and retried with exponential backoff (200 ms … 10 s) without limit: skipping
     * would lose data, so the partition lags until the dependency recovers.
     */
    public static DefaultErrorHandler deadLetterOnPoison(KafkaTemplate<?, ?> template) {
        var recoverer = new DeadLetterPublishingRecoverer(template,
                (record, ex) -> new TopicPartition(record.topic() + DLQ_SUFFIX, -1));
        var backOff = new ExponentialBackOff(200, 2.0);
        backOff.setMaxInterval(10_000);
        backOff.setMaxElapsedTime(Long.MAX_VALUE);
        var handler = new DefaultErrorHandler(recoverer, backOff);
        handler.addNotRetryableExceptions(PoisonEventException.class);
        return handler;
    }
}
