package io.votee.payment.infrastructure.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;

import io.votee.platform.kafka.KafkaErrorHandling;

@Configuration(proxyBeanMethods = false)
class KafkaConfig {
    /** Topics are created explicitly (broker auto-creation is off); creating an existing topic is a no-op. */
    @Bean
    KafkaAdmin.NewTopics paymentTopics(PaymentProperties props) {
        return new KafkaAdmin.NewTopics(
                TopicBuilder.name(props.paymentEventsTopic()).partitions(6).replicas(1).build(),
                TopicBuilder.name(props.paymentEventsTopic() + KafkaErrorHandling.DLQ_SUFFIX).partitions(6).replicas(1).build());
    }
}
