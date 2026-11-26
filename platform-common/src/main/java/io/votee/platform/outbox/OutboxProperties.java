package io.votee.platform.outbox;

import java.time.Duration;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param routes       event type → topic; every event type a service writes must be routed
 * @param batchSize    rows per relay transaction
 * @param pollInterval delay between relay passes
 * @param relayEnabled run the scheduled relay (tests drive it manually); a service that publishes nothing turns the
 *                     relay and the cleanup off
 * @param retention    how long a published row is kept before the cleanup deletes it
 * @param cleanupInterval delay between cleanup passes
 */
@ConfigurationProperties("votee.outbox")
public record OutboxProperties(Map<String, String> routes, Integer batchSize, Duration pollInterval, Boolean relayEnabled,
                               Duration retention, Duration cleanupInterval) {
    public OutboxProperties {
        routes = routes == null ? Map.of() : Map.copyOf(routes);
        batchSize = batchSize == null ? 200 : batchSize;
        pollInterval = pollInterval == null ? Duration.ofMillis(200) : pollInterval;
        relayEnabled = relayEnabled == null || relayEnabled;
        retention = retention == null ? Duration.ofDays(7) : retention;
        cleanupInterval = cleanupInterval == null ? Duration.ofMinutes(10) : cleanupInterval;
    }
}
