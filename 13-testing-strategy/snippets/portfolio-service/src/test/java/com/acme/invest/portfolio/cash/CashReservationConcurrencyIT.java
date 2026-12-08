package com.acme.invest.portfolio.cash;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.containers.PostgreSQLContainer;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves "no double spend" under real concurrency against real PostgreSQL.
 *
 * <p>Rules for a concurrency test that means something:
 * <ul>
 *   <li>NOT @Transactional: each thread must run its own transaction, exactly as in production.
 *       A test-managed transaction would put everything on one connection and hide the race.</li>
 *   <li>Real database, not H2/mocks: the property under test IS the database's locking behaviour.</li>
 *   <li>A start latch releases all threads at once to maximise contention.</li>
 *   <li>Assert invariants (sum of reservations never exceeds the balance; exactly N winners), not
 *       timings. Repeat it: one green run of a race test proves little.</li>
 *   <li>The connection pool must allow real parallelism (pool size >= a few threads).</li>
 * </ul>
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=20")
@Import(CashReservationConcurrencyIT.Containers.class)
class CashReservationConcurrencyIT {

    @TestConfiguration(proxyBeanMethods = false)
    static class Containers {
        @Bean
        @ServiceConnection
        PostgreSQLContainer<?> postgres() {
            return new PostgreSQLContainer<>("postgres:16-alpine");
        }
    }

    private static final int THREADS = 50;
    private static final BigDecimal BALANCE = new BigDecimal("1000.00");
    private static final BigDecimal ORDER_AMOUNT = new BigDecimal("100.00"); // exactly 10 can fit

    @Autowired CashReservationService service;
    @Autowired JdbcClient jdbc;

    private String accountId;

    @BeforeEach
    void fundAccount() {
        accountId = "acc-" + UUID.randomUUID(); // fresh row per repetition: no cleanup coupling between runs
        jdbc.sql("INSERT INTO cash_balances (account_id, currency, balance) VALUES (:a, 'EUR', :b)")
                .param("a", accountId).param("b", BALANCE).update();
    }

    @RepeatedTest(5)
    void fifty_concurrent_reservations_never_exceed_the_balance() throws Exception {
        var outcome = runConcurrently(orderId -> service.reserve(accountId, orderId, "EUR", ORDER_AMOUNT));

        assertThat(outcome.succeeded()).isEqualTo(10);
        assertThat(outcome.rejected()).isEqualTo(THREADS - 10);
        assertThat(reserved()).isEqualByComparingTo(BALANCE);
        assertThat(reservationRows()).isEqualTo(10); // rejected attempts rolled back their reservation row
    }

    @Test
    void the_same_order_retried_concurrently_reserves_only_once() throws Exception {
        var outcome = runConcurrently(ignored -> service.reserve(accountId, accountId + "-retry", "EUR", ORDER_AMOUNT));

        assertThat(outcome.succeeded()).isEqualTo(THREADS); // every retry is answered "reserved"...
        assertThat(reserved()).isEqualByComparingTo("100.00"); // ...but the money moved once
    }

    /*
     * Run the same test against reserveNaively(...) and it typically fails: more than 10 "successes"
     * and, without the CHECK constraint, reserved > balance. With the CHECK constraint the database
     * turns the bug into exceptions instead of a silent double spend - which is why the constraint
     * exists even though the application "already checks".
     */

    private record Outcome(int succeeded, int rejected) {}

    private Outcome runConcurrently(ThrowingFunction attempt) throws InterruptedException, ExecutionException {
        var start = new CountDownLatch(1);
        var succeeded = new AtomicInteger();
        var rejected = new AtomicInteger();
        var futures = new ArrayList<Future<?>>();

        // Virtual threads are cheap to create; the real concurrency limit is the connection pool.
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < THREADS; i++) {
                var orderId = accountId + "-ord-" + i;      // unique per repetition (cash_reservations PK)
                futures.add(executor.submit((Callable<Void>) () -> {
                    start.await();                         // everyone waits at the gate...
                    try {
                        if (attempt.apply(orderId)) succeeded.incrementAndGet();
                    } catch (CashReservationService.InsufficientFundsException e) {
                        rejected.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();                             // ...and starts at the same instant
            for (var f : futures) {
                f.get(30, TimeUnit.SECONDS);               // propagate unexpected exceptions (deadlocks, constraint violations)
            }
        } catch (java.util.concurrent.TimeoutException e) {
            throw new AssertionError("Reservations did not finish: possible deadlock", e);
        }
        return new Outcome(succeeded.get(), rejected.get());
    }

    @FunctionalInterface
    private interface ThrowingFunction {
        boolean apply(String orderId) throws Exception;
    }

    private BigDecimal reserved() {
        return jdbc.sql("SELECT reserved FROM cash_balances WHERE account_id = :a AND currency = 'EUR'")
                .param("a", accountId).query(BigDecimal.class).single();
    }

    private int reservationRows() {
        return jdbc.sql("SELECT count(*) FROM cash_reservations WHERE account_id = :a")
                .param("a", accountId).query(Integer.class).single();
    }
}
