package io.github.mojtaba98mz.bullion.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import io.github.mojtaba98mz.bullion.platform.TestApplication.Ping;
import io.github.mojtaba98mz.bullion.platform.outbox.OutboxWriter;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

@AutoConfigureTracing
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.kafka.template.observation-enabled=true")
class OutboxTracingIntegrationTest extends ContainersSupport {

    @Autowired
    OutboxWriter outbox;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    ObservationRegistry observations;

    @Autowired
    Tracer tracer;

    @Autowired
    JdbcClient jdbc;

    @LocalServerPort
    int port;

    @Test
    void consumerSeesTheTraceOfTheRequestThatWroteTheMessage() {
        String topic = uniqueTopic("t-trace");
        AtomicReference<String> traceId = new AtomicReference<>();

        Observation.createNotStarted("test.request", observations).observe(() -> {
            traceId.set(tracer.currentSpan().context().traceId());
            transactions.executeWithoutResult(s -> outbox.append(topic, "alice", "Ping", new Ping("x")));
        });

        List<ConsumerRecord<String, String>> records = read(topic, 1, Duration.ofSeconds(15));
        assertThat(records).hasSize(1);
        assertThat(header(records.getFirst(), "traceparent"))
                .matches("00-" + traceId.get() + "-[0-9a-f]{16}-[0-9a-f]{2}");
    }

    @Test
    void messageWrittenWithoutATraceIsStillPublished() {
        String topic = uniqueTopic("t-untraced");

        UUID id = transactions.execute(s -> outbox.append(topic, "alice", "Ping", new Ping("x")));

        assertThat(read(topic, 1, Duration.ofSeconds(15))).hasSize(1);
        assertThat(jdbc.sql("SELECT trace_context FROM outbox_messages WHERE id = :id")
                .param("id", id).query(String.class).optional()).isEmpty();
    }

    @Test
    void httpResponsesCarryTheTraceId() {
        ResponseEntity<String> response = RestClient.create("http://localhost:" + port)
                .get().uri("/ping").retrieve().toEntity(String.class);

        assertThat(response.getHeaders().getFirst("X-Trace-Id")).matches("[0-9a-f]{32}");
    }
}
