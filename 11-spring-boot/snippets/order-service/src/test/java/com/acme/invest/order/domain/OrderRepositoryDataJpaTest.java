package com.acme.invest.order.domain;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JPA slice against a REAL PostgreSQL (not H2): our SQL uses ON CONFLICT, partial indexes and
 * TIMESTAMPTZ, and H2's "compatibility modes" hide exactly the bugs you want to catch.
 * - @DataJpaTest: entities, repositories, Flyway, DataSource, TestEntityManager; each test runs in a
 *   transaction that is ROLLED BACK at the end.
 * - Replace.NONE: do not swap our DataSource for an embedded database.
 * - @ServiceConnection: Boot derives the JDBC url/user/password from the container (no
 *   @DynamicPropertySource boilerplate).
 * - static @Container: one container per test class, started before the context.
 *
 * Testcontainers 1.x package shown (Boot 3.5). Testcontainers 2 (Boot 4) moves it to
 * org.testcontainers.postgresql.PostgreSQLContainer and drops the generic parameter.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
class OrderRepositoryDataJpaTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    OrderRepository orders;

    @Autowired
    TestEntityManager em;

    private static final UUID ACCOUNT = UUID.randomUUID();

    @Test
    void countsOnlyOpenOrdersOfTheAccount() {
        persist(order(OrderType.LIMIT, Instant.parse("2026-01-05T09:00:00Z"), OrderStatus.VALIDATED));
        persist(order(OrderType.MARKET, Instant.parse("2026-01-05T09:00:00Z"), OrderStatus.REJECTED));

        assertThat(orders.countByAccountIdAndStatusIn(ACCOUNT, OrderStatus.OPEN)).isEqualTo(1);
    }

    @Test
    void bulkExpiryCancelsOnlyOldOpenLimitOrdersAndBumpsVersion() {
        Order old = persist(order(OrderType.LIMIT, Instant.parse("2026-01-01T09:00:00Z"), OrderStatus.VALIDATED));
        Order fresh = persist(order(OrderType.LIMIT, Instant.parse("2026-01-05T09:00:00Z"), OrderStatus.VALIDATED));
        em.clear();

        int expired = orders.expireLimitOrdersCreatedBefore(Instant.parse("2026-01-04T00:00:00Z"), OrderStatus.OPEN);

        assertThat(expired).isEqualTo(1);
        Order reloaded = orders.findById(old.getOrderId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(reloaded.getVersion()).isEqualTo(old.getVersion() + 1);
        assertThat(orders.findById(fresh.getOrderId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.VALIDATED);
    }

    private Order persist(Order order) {
        Order saved = em.persistFlushFind(order);   // INSERT now, then reload from DB: catches mapping errors
        em.detach(saved);
        return saved;
    }

    private static Order order(OrderType type, Instant createdAt, OrderStatus targetStatus) {
        Order o = Order.newOrder(ACCOUNT, "IE00B4L5Y983", Side.BUY, type, BigDecimal.ONE,
                type == OrderType.LIMIT ? new BigDecimal("101.50") : null, Currency.getInstance("EUR"), createdAt);
        o.transitionTo(targetStatus);
        return o;
    }
}
