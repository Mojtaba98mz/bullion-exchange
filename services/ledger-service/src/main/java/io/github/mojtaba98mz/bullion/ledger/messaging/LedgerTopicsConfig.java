package io.github.mojtaba98mz.bullion.ledger.messaging;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** The ledger owns its command interface: the topic other services send to, and the one it answers on. */
@Configuration
class LedgerTopicsConfig {

    @Bean
    NewTopic ledgerCommandsTopic(@Value("${ledger.topics.commands}") String topic) {
        return TopicBuilder.name(topic).partitions(6).replicas(1).build();
    }

    @Bean
    NewTopic ledgerRepliesTopic(@Value("${ledger.topics.replies}") String topic) {
        return TopicBuilder.name(topic).partitions(6).replicas(1).build();
    }
}
