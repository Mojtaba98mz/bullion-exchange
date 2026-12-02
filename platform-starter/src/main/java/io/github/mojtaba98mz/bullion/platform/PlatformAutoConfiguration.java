package io.github.mojtaba98mz.bullion.platform;

import io.github.mojtaba98mz.bullion.platform.inbox.InboxGuard;
import io.github.mojtaba98mz.bullion.platform.messaging.IncomingMessage;
import io.github.mojtaba98mz.bullion.platform.outbox.OutboxProperties;
import io.github.mojtaba98mz.bullion.platform.outbox.OutboxRelay;
import io.github.mojtaba98mz.bullion.platform.outbox.OutboxWriter;
import io.github.mojtaba98mz.bullion.platform.tracing.TraceIdResponseFilter;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.task.TaskDecorator;
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.databind.json.JsonMapper;

/** Outbox, inbox and listener error handling for every service that includes the starter. */
@AutoConfiguration
@EnableScheduling
@EnableConfigurationProperties(OutboxProperties.class)
public class PlatformAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(PlatformAutoConfiguration.class);

    @Bean
    OutboxWriter outboxWriter(JdbcClient jdbc, JsonMapper json, ObjectProvider<Tracer> tracer,
                              ObjectProvider<Propagator> propagator) {
        return new OutboxWriter(jdbc, json, tracer.getIfAvailable(), propagator.getIfAvailable());
    }

    @Bean
    OutboxRelay outboxRelay(JdbcClient jdbc, TransactionTemplate transactions, KafkaTemplate<String, String> kafka,
                            OutboxProperties properties, JsonMapper json, ObjectProvider<Tracer> tracer,
                            ObjectProvider<Propagator> propagator) {
        return new OutboxRelay(jdbc, transactions, kafka, properties, json, tracer.getIfAvailable(),
                propagator.getIfAvailable());
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    TraceIdResponseFilter traceIdResponseFilter(ObjectProvider<Tracer> tracer) {
        return new TraceIdResponseFilter(tracer);
    }

    /**
     * Copies the trace context (and MDC) onto threads of Boot's task executor, so {@code @Async} work stays in the
     * trace of the request that started it.
     */
    @Bean
    @ConditionalOnMissingBean(TaskDecorator.class)
    ContextPropagatingTaskDecorator contextPropagatingTaskDecorator() {
        return new ContextPropagatingTaskDecorator();
    }

    @Bean
    InboxGuard inboxGuard(JdbcClient jdbc) {
        return new InboxGuard(jdbc);
    }

    /**
     * A record that keeps failing (unreadable payload, a bug) is retried twice, then logged and skipped, so one
     * poison message cannot block its partition forever.
     */
    @Bean
    @ConditionalOnMissingBean(CommonErrorHandler.class)
    DefaultErrorHandler kafkaErrorHandler() {
        return new DefaultErrorHandler((record, exception) -> log.error(
                "Giving up on record {}-{}@{} (message-id {}): {}", record.topic(), record.partition(),
                record.offset(), messageId(record), exception.toString()),
                new FixedBackOff(500, 2));
    }

    @SuppressWarnings("unchecked")
    private static String messageId(ConsumerRecord<?, ?> record) {
        try {
            return IncomingMessage.from((ConsumerRecord<String, String>) record).id().toString();
        } catch (RuntimeException e) {
            return "unknown";
        }
    }
}
