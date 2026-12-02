package io.github.mojtaba98mz.bullion.price.tick;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
class TickTopicConfig {

    /** Ticks are worthless after a few seconds; an hour of retention is plenty for debugging. */
    @Bean
    NewTopic pricesTicksTopic(@Value("${pricefeed.ticks.topic:prices.ticks}") String topic) {
        return TopicBuilder.name(topic).partitions(3).replicas(1).config("retention.ms", "3600000").build();
    }
}
