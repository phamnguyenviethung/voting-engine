package io.votee.platform;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

import io.votee.platform.events.EventReader;
import io.votee.platform.outbox.OutboxCleanup;
import io.votee.platform.outbox.OutboxProperties;
import io.votee.platform.outbox.OutboxRelay;
import io.votee.platform.outbox.OutboxWriter;
import io.votee.platform.web.ApiExceptionHandler;
import tools.jackson.databind.ObjectMapper;

/** Import into a service to get the outbox, event parsing and the shared error format. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(OutboxProperties.class)
@Import(ApiExceptionHandler.class)
public class PlatformConfiguration {

    @Bean
    OutboxWriter outboxWriter(JdbcClient jdbc, ObjectMapper mapper) {
        return new OutboxWriter(jdbc, mapper);
    }

    @Bean
    OutboxRelay outboxRelay(JdbcClient jdbc, TransactionTemplate tx, KafkaTemplate<String, String> kafka,
                            ObjectMapper mapper, OutboxProperties props) {
        return new OutboxRelay(jdbc, tx, kafka, mapper, props);
    }

    @Bean
    OutboxCleanup outboxCleanup(JdbcClient jdbc, OutboxProperties props) {
        return new OutboxCleanup(jdbc, props.retention());
    }

    @Bean
    EventReader eventReader(ObjectMapper mapper) {
        return new EventReader(mapper);
    }

    @Bean
    RelaySchedule relaySchedule(OutboxRelay relay, OutboxProperties props) {
        return new RelaySchedule(relay, props);
    }

    @Bean
    CleanupSchedule cleanupSchedule(OutboxCleanup cleanup, OutboxProperties props) {
        return new CleanupSchedule(cleanup, props);
    }

    /** Runs the relay on a fixed delay unless disabled (votee.outbox.relay-enabled=false). */
    static class RelaySchedule {
        private final OutboxRelay relay;
        private final OutboxProperties props;

        RelaySchedule(OutboxRelay relay, OutboxProperties props) {
            this.relay = relay;
            this.props = props;
        }

        @Scheduled(fixedDelayString = "${votee.outbox.poll-interval:200ms}")
        void run() {
            if (props.relayEnabled()) {
                relay.drain();
            }
        }
    }

    /** Deletes old published rows on a fixed delay, unless the service publishes nothing (votee.outbox.relay-enabled=false). */
    static class CleanupSchedule {
        private final OutboxCleanup cleanup;
        private final OutboxProperties props;

        CleanupSchedule(OutboxCleanup cleanup, OutboxProperties props) {
            this.cleanup = cleanup;
            this.props = props;
        }

        @Scheduled(fixedDelayString = "${votee.outbox.cleanup-interval:10m}", initialDelayString = "${votee.outbox.cleanup-interval:10m}")
        void run() {
            if (props.relayEnabled()) {
                cleanup.runSafely();
            }
        }
    }
}
