package com.acme.invest.portfolio;

import com.acme.invest.common.events.EventEnvelope;
import com.acme.invest.common.money.Money;
import com.acme.invest.config.KafkaTopicsConfig;
import com.acme.invest.execution.events.ExecutionReported;
import com.acme.invest.order.events.OrderEvent.Side;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Integration test against a REAL broker and a REAL PostgreSQL (Testcontainers), not mocks:
 * the things that break in production (serialisation, offsets, transactions, SQL upserts,
 * DLT routing) are exactly the things mocks would hide.
 */
@SpringBootTest(classes = ExecutionListenerIT.TestApp.class)
@Testcontainers
class ExecutionListenerIT {

    // Pin image versions: a floating "latest" makes the build non-reproducible.
    @Container
    @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:4.1.0");

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @ComponentScan(basePackages = {"com.acme.invest.portfolio.messaging", "com.acme.invest.portfolio.config",
            "com.acme.invest.config"},
            // RF=3 topic definitions cannot be created on a single test broker; topics auto-create here.
            excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = KafkaTopicsConfig.class))
    static class TestApp {
    }

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    JdbcClient jdbc;

    @Test
    void sameEventDeliveredTwiceIsAppliedOnce() throws Exception {
        var accountId = UUID.randomUUID();
        var event = EventEnvelope.root("ExecutionReported", 1, Instant.parse("2026-12-01T10:15:30Z"),
                "execution-service",
                new ExecutionReported("EX-" + UUID.randomUUID(), UUID.randomUUID(), accountId, "IE00B4L5Y983",
                        Side.BUY, new BigDecimal("10"), Money.of("85.40", "EUR"), Money.of("1.00", "EUR"),
                        Instant.parse("2026-12-01T10:15:30Z")));
        String json = objectMapper.writeValueAsString(event);

        // Simulate a producer retry / relay crash: the identical record is published twice.
        sendRaw(accountId.toString(), json);
        sendRaw(accountId.toString(), json);

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            BigDecimal qty = jdbc.sql("SELECT quantity FROM position WHERE account_id = :a AND isin = 'IE00B4L5Y983'")
                    .param("a", accountId).query(BigDecimal.class).optional().orElse(BigDecimal.ZERO);
            assertThat(qty).isEqualByComparingTo("10");          // not 20
        });
        Integer processed = jdbc.sql("SELECT count(*) FROM processed_event WHERE event_id = :id")
                .param("id", event.eventId()).query(Integer.class).single();
        assertThat(processed).isEqualTo(1);
    }

    @Test
    void poisonPillGoesToDeadLetterTopicAndDoesNotBlockThePartition() throws Exception {
        String key = UUID.randomUUID().toString();
        sendRaw(key, "{not-json");

        try (var consumer = new KafkaConsumer<String, byte[]>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-dlt-reader-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"),
                new StringDeserializer(), new ByteArrayDeserializer())) {
            consumer.subscribe(List.of("executions.v1.portfolio-service.dlt"));
            await().atMost(Duration.ofSeconds(30)).until(() ->
                    StreamSupport.stream(consumer.poll(Duration.ofMillis(500)).spliterator(), false)
                            .anyMatch(r -> key.equals(r.key())
                                    && r.headers().lastHeader("kafka_dlt-exception-fqcn") != null));
        }
    }

    /** Publishes raw strings, bypassing our serializers, so the test can also send garbage. */
    private void sendRaw(String key, String value) throws Exception {
        var pf = new DefaultKafkaProducerFactory<String, String>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ProducerConfig.ACKS_CONFIG, "all"),
                new StringSerializer(), new StringSerializer());
        try {
            new KafkaTemplate<>(pf).send(new ProducerRecord<>("executions.v1", key, value)).get();
        } finally {
            pf.destroy();
        }
    }
}
