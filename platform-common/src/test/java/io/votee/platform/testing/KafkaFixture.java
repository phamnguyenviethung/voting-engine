package io.votee.platform.testing;

import java.util.UUID;

/** Kafka settings for integration tests (docker-compose broker or VOTEE_TEST_KAFKA_BROKERS). */
public final class KafkaFixture {
    private KafkaFixture() {}

    public static String brokers() {
        String v = System.getenv("VOTEE_TEST_KAFKA_BROKERS");
        return v == null || v.isBlank() ? "localhost:19092" : v;
    }

    /** A unique topic name; the service under test creates it through its NewTopic beans. */
    public static String topic(String base) {
        return "test." + base + "." + UUID.randomUUID().toString().substring(0, 8);
    }
}
