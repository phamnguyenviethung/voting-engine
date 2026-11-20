package io.votee.platform.outbox;

import java.time.Duration;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param routes       event type → topic; every event type a service writes must be routed
 * @param batchSize    rows per relay transaction
 * @param pollInterval delay between relay passes
 * @param relayEnabled run the scheduled relay (tests drive it manually)
 */
@ConfigurationProperties("votee.outbox")
public record OutboxProperties(Map<String, String> routes, Integer batchSize, Duration pollInterval, Boolean relayEnabled) {
    public OutboxProperties {
        routes = routes == null ? Map.of() : Map.copyOf(routes);
        batchSize = batchSize == null ? 200 : batchSize;
        pollInterval = pollInterval == null ? Duration.ofMillis(200) : pollInterval;
        relayEnabled = relayEnabled == null || relayEnabled;
    }
}
