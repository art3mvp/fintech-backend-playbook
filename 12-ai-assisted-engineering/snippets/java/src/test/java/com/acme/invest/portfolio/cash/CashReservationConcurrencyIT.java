package com.acme.invest.portfolio.cash;

import com.acme.invest.common.money.Money;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The test that would have caught AI example #3. A unit test with a mocked repository can never
 * find a race: you need real concurrency against a real database (Testcontainers PostgreSQL).
 * Assumes Flyway creates cash_balances / cash_reservations on startup.
 */
@SpringBootTest
@Testcontainers
class CashReservationConcurrencyIT {

    @Container
    @ServiceConnection // Spring Boot 3.1+: wires the datasource to the container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired CashReservationService service;
    @Autowired JdbcTemplate jdbc;

    @Test
    void concurrentReservationsNeverOverdraw() throws Exception {
        UUID accountId = UUID.randomUUID();
        jdbc.update("INSERT INTO cash_balances (account_id, currency, available, reserved, version) VALUES (?, 'EUR', 1000.00, 0, 0)",
                accountId);

        int attempts = 20;                         // 20 x 100 EUR against 1,000 EUR available
        var start = new CountDownLatch(1);
        var succeeded = new AtomicInteger();
        var rejected = new AtomicInteger();

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < attempts; i++) {
                pool.submit(() -> {
                    start.await();                 // release all threads at once to maximise overlap
                    try {
                        service.reserve(UUID.randomUUID(), accountId, Money.of("100.00", "EUR"));
                        succeeded.incrementAndGet();
                    } catch (CashReservationService.InsufficientFundsException e) {
                        rejected.incrementAndGet();
                    }
                    return null;
                });
            }
            start.countDown();
        } // close() waits for all tasks

        BigDecimal available = jdbc.queryForObject(
                "SELECT available FROM cash_balances WHERE account_id = ?", BigDecimal.class, accountId);

        assertThat(succeeded.get()).isEqualTo(10);
        assertThat(rejected.get()).isEqualTo(10);
        assertThat(available).isEqualByComparingTo("0.00"); // never negative
    }

    @Test
    void retriedReservationForSameOrderIsIdempotent() {
        UUID accountId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        jdbc.update("INSERT INTO cash_balances (account_id, currency, available, reserved, version) VALUES (?, 'EUR', 500.00, 0, 0)",
                accountId);

        service.reserve(orderId, accountId, Money.of("200.00", "EUR"));
        service.reserve(orderId, accountId, Money.of("200.00", "EUR")); // client retry

        BigDecimal reserved = jdbc.queryForObject(
                "SELECT reserved FROM cash_balances WHERE account_id = ?", BigDecimal.class, accountId);
        assertThat(reserved).isEqualByComparingTo("200.00");
    }
}
