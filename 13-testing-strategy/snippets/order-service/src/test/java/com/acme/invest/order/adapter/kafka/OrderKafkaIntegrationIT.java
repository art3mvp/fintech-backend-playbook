package com.acme.invest.order.adapter.kafka;

import com.acme.invest.order.adapter.persistence.OrderEntity;
import com.acme.invest.order.adapter.persistence.OrderJpaRepository;
import com.acme.invest.order.application.CashReservationPort;
import com.acme.invest.order.application.PlaceOrderCommand;
import com.acme.invest.order.application.PlaceOrderService;
import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;
import com.acme.invest.order.testsupport.KafkaContainerConfig;
import com.acme.invest.order.testsupport.PostgresContainerConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.kafka.KafkaContainer;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

/**
 * Full Spring context + real Kafka + real PostgreSQL. Few of these, each covering a seam that
 * only exists at runtime: serializer config, topic names, listener container, transactions.
 *
 * <p>Async rule: never Thread.sleep(). Awaitility polls until the condition holds (fast when the
 * system is fast) and fails with a clear message after a generous ceiling (robust when CI is slow).
 * <p>Assumes application.yaml configures Spring Kafka's JSON serializer/deserializer (or a JSON
 * message converter) so the listener receives ExecutionEvent records.
 * <p>Isolation rule: every test uses fresh ids (UUIDs) and its own consumer group, because the
 * broker and the database are shared by all tests in the cached context.
 */
@SpringBootTest
@Import({PostgresContainerConfig.class, KafkaContainerConfig.class})
class OrderKafkaIntegrationIT {

    @Autowired PlaceOrderService placeOrder;
    @Autowired OrderJpaRepository orders;
    @Autowired KafkaTemplate<String, Object> kafkaTemplate;
    @Autowired KafkaContainer kafka;
    @Autowired ObjectMapper json;

    // Other services are out of scope here: stub the ports, test OUR wiring.
    @MockitoBean CashReservationPort cash;

    @Test
    void placing_an_order_publishes_OrderPlaced_on_orders_v1_keyed_by_order_id() throws Exception {
        given(cash.reserve(any(), any(), any())).willReturn(true);
        var accountId = "acc-" + UUID.randomUUID();
        List<ConsumerRecord<String, String>> received = new CopyOnWriteArrayList<>();

        try (var consumer = testConsumer()) {
            consumer.subscribe(List.of("orders.v1"));

            var result = placeOrder.place(new PlaceOrderCommand(accountId, "US0378331005", Side.BUY,
                    OrderType.LIMIT, new BigDecimal("2"), Money.of("150.00", "USD")));

            await().atMost(Duration.ofSeconds(20))          // ceiling, not a delay
                    .pollInterval(Duration.ofMillis(200))
                    .untilAsserted(() -> {
                        consumer.poll(Duration.ofMillis(100)).forEach(received::add);
                        assertThat(received)
                                .filteredOn(r -> r.key().equals(result.orderId()))
                                .singleElement()
                                .satisfies(r -> {
                                    var body = json.readTree(r.value());
                                    assertThat(body.path("accountId").asText()).isEqualTo(accountId);
                                    // amounts on the wire are strings/decimals, never binary floating point
                                    assertThat(new BigDecimal(body.path("reservedAmount").path("amount").asText()))
                                            .isPositive();
                                });
                    });
        }
    }

    @Test
    void a_fill_on_executions_v1_updates_the_order_exactly_once_even_if_redelivered() {
        var orderId = "ord-" + UUID.randomUUID();
        orders.saveAndFlush(new OrderEntity(orderId, "acc-1", "US0378331005", "BUY", "LIMIT",
                new BigDecimal("10"), new BigDecimal("150.00"), "USD", "ROUTED", Instant.parse("2026-03-02T09:30:00Z")));
        var fill = Map.of(
                "executionId", "exec-" + UUID.randomUUID(),
                "orderId", orderId,
                "quantity", "3",
                "price", "149.95",
                "currency", "USD",
                "executedAt", "2026-03-02T09:30:01Z");

        kafkaTemplate.send("executions.v1", orderId, fill);
        kafkaTemplate.send("executions.v1", orderId, fill); // at-least-once delivery: same execution twice

        // 1) wait until the first delivery has been applied...
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(orders.findById(orderId).orElseThrow().getFilledQuantity()).isEqualByComparingTo("3"));

        // 2) ...then prove a NEGATIVE: it must STAY 3 for a while (the duplicate must not add another 3).
        //    during() fails as soon as the condition is false within the window.
        await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            var order = orders.findById(orderId).orElseThrow();
            assertThat(order.getStatus()).isEqualTo("PARTIALLY_FILLED");
            assertThat(order.getFilledQuantity()).isEqualByComparingTo("3");
        });
    }

    private KafkaConsumer<String, String> testConsumer() {
        return new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(), // own group: never steal the app's partitions
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",          // do not miss a record produced before assignment
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class));
    }
}
