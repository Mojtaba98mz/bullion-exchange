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
import org.apache.kafka.common.TopicPartition;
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
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.backoff.ExponentialBackOff;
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
     * Two kinds of failure, handled in opposite ways.
     *
     * <ul>
     *   <li><b>Transient</b> (the service's database is briefly unreachable, a connection or transaction cannot be
     *       had): retried with exponential backoff, up to 30 s apart, <em>until it works</em>. The partition waits;
     *       skipping would lose the message, and every other record would fail the same way anyway.</li>
     *   <li><b>Everything else</b> (unreadable payload, a bug, a broken invariant): will fail the same way every time,
     *       so it is not retried. It goes to {@code <topic>.DLT} for a person to look at, and the partition moves on.
     *       Nothing disappears into a log line.</li>
     * </ul>
     */
    @Bean
    @ConditionalOnMissingBean(CommonErrorHandler.class)
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafka) {
        // Partition -1: let Kafka choose, so the DLT does not need as many partitions as the source topic.
        DeadLetterPublishingRecoverer deadLetters = new DeadLetterPublishingRecoverer(kafka,
                (record, exception) -> new TopicPartition(record.topic() + ".DLT", -1));
        ExponentialBackOff untilItWorks = new ExponentialBackOff(500, 2.0);
        untilItWorks.setMaxInterval(30_000);

        DefaultErrorHandler handler = new DefaultErrorHandler((record, exception) -> {
            log.error("Sending record {}-{}@{} (message-id {}) to {}.DLT: {}", record.topic(), record.partition(),
                    record.offset(), messageId(record), record.topic(), exception.toString());
            deadLetters.accept(record, exception);
        }, untilItWorks);
        handler.defaultFalse();
        handler.addRetryableExceptions(TransientDataAccessException.class, RecoverableDataAccessException.class,
                DataAccessResourceFailureException.class, CannotCreateTransactionException.class);
        return handler;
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
