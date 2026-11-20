package io.votee.campaign.messaging;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;

import io.votee.campaign.app.CampaignProperties;
import io.votee.platform.kafka.KafkaErrorHandling;

@Configuration(proxyBeanMethods = false)
class KafkaConfig {

    /** Topics this service owns or consumes; creation is idempotent. */
    @Bean
    KafkaAdmin.NewTopics campaignTopics(CampaignProperties props) {
        return new KafkaAdmin.NewTopics(
                topic(props.campaignEventsTopic()), topic(props.campaignEventsTopic() + KafkaErrorHandling.DLQ_SUFFIX),
                topic(props.tallyEventsTopic()), topic(props.tallyEventsTopic() + KafkaErrorHandling.DLQ_SUFFIX));
    }

    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
        return KafkaErrorHandling.deadLetterOnPoison(template);
    }

    private static NewTopic topic(String name) {
        return TopicBuilder.name(name).partitions(6).replicas(1).build();
    }
}
