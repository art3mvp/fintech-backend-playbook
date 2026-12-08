package com.acme.invest.order;

import com.acme.invest.order.antipattern.SelfInvokingOrderService;
import com.acme.invest.order.app.OrderService;
import com.acme.invest.order.app.PlaceOrderCommand;
import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderRepository;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;
import com.acme.invest.order.pricing.PricingGateway;
import com.acme.invest.order.pricing.Quote;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.kafka.KafkaContainer;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

/**
 * Full context, real PostgreSQL and Kafka via Testcontainers. Expensive (seconds to start), so:
 *  - keep these few and focused on wiring that slices cannot prove (transactions + events + Kafka);
 *  - keep the context configuration IDENTICAL across integration tests (same @Import, profiles and
 *    @MockitoBean set) so Spring's test context cache reuses one context. Every new combination of
 *    mocks/properties = a new context = more containers and more startup time.
 *
 * webEnvironment defaults to MOCK (no real port); we test the service layer directly here.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, SelfInvokingOrderService.class})
class OrderPlacementIntegrationTest {

    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final String ISIN = "IE00B4L5Y983";

    @Autowired OrderService orderService;
    @Autowired SelfInvokingOrderService selfInvokingOrderService;
    @Autowired OrderRepository orders;
    @Autowired KafkaContainer kafka;

    @MockitoBean PricingGateway pricing;   // remote dependency: stubbed, we are not testing pricing-service
    @MockitoBean JwtDecoder jwtDecoder;    // no identity provider in tests

    private KafkaConsumer<String, String> consumer;

    @BeforeEach
    void setUp() {
        given(pricing.latestQuote(anyString())).willAnswer(inv -> new Quote(ISIN,
                Money.of("100.00", "EUR"), Money.of("100.10", "EUR"), Instant.now()));
        consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"),
                new StringDeserializer(), new StringDeserializer());
        consumer.subscribe(List.of("orders.v1"));
    }

    @AfterEach
    void tearDown() {
        consumer.close();
    }

    @Test
    void placedOrderIsCommittedAndPublishedAfterCommit() {
        Order order = orderService.place(command());

        assertThat(orders.findById(order.getOrderId())).isPresent();
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(keysOn(Duration.ofMillis(500))).contains(order.getOrderId().toString()));
    }

    /** Proves the self-invocation bug: the row is saved, but the AFTER_COMMIT listener never fires. */
    @Test
    void selfInvocationSavesTheOrderButSilentlyLosesTheEvent() {
        Order order = selfInvokingOrderService.place(command());

        assertThat(orders.findById(order.getOrderId())).isPresent();   // looks fine...
        List<String> seen = new ArrayList<>();
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {                          // absence check: poll for a while
            seen.addAll(keysOn(Duration.ofMillis(500)));
        }
        assertThat(seen).doesNotContain(order.getOrderId().toString()); // ...but no event was published
    }

    private List<String> keysOn(Duration pollTimeout) {
        List<String> keys = new ArrayList<>();
        for (ConsumerRecord<String, String> rec : consumer.poll(pollTimeout)) {
            keys.add(rec.key());
        }
        return keys;
    }

    private static PlaceOrderCommand command() {
        return new PlaceOrderCommand(ACCOUNT, ISIN, Side.BUY, OrderType.MARKET,
                new BigDecimal("2"), null, Currency.getInstance("EUR"));
    }
}
