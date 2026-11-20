package io.votee.credit.messaging;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;

import io.votee.credit.app.CreditProperties;
import io.votee.platform.kafka.KafkaErrorHandling;

@Configuration(proxyBeanMethods = false)
class KafkaConfig {
    /** The consumed topic is owned by Voting Core; creating it here is idempotent and eases local runs. */
    @Bean
    KafkaAdmin.NewTopics creditTopics(CreditProperties props) {
        return new KafkaAdmin.NewTopics(
                TopicBuilder.name(props.voteEventsTopic()).partitions(6).replicas(1).build(),
                TopicBuilder.name(props.voteEventsTopic() + KafkaErrorHandling.DLQ_SUFFIX).partitions(6).replicas(1).build());
    }

    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
        return KafkaErrorHandling.deadLetterOnPoison(template);
    }
}
