package com.acme.invest.portfolio.cash;

import com.acme.invest.portfolio.cash.CashReservationService.ReservationResult;
import com.acme.invest.shared.Money;
import com.acme.invest.support.AbstractPostgresIT;
import com.acme.invest.support.TestData;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CashReservationServiceIT extends AbstractPostgresIT {

    @Autowired CashReservationService service;
    @Autowired JdbcClient jdbc;

    @Test
    void concurrentReservationsNeverOverdraw() throws Exception {
        var accountId = TestData.accountWithCash(jdbc, new BigDecimal("1000.00"));
        int attempts = 10;                       // 10 x 200 EUR against 1,000 EUR
        var startGate = new CountDownLatch(1);

        var results = new ArrayList<Future<ReservationResult>>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < attempts; i++) {
                Callable<ReservationResult> task = () -> {
                    startGate.await();           // release all threads at once to maximise contention
                    return service.reserveForOrder(accountId, UUID.randomUUID(), Money.of("200.00", "EUR"));
                };
                results.add(pool.submit(task));
            }
            startGate.countDown();
        }                                        // close() waits for all tasks

        int succeeded = 0, rejected = 0;
        for (var f : results) {
            try {
                f.get();
                succeeded++;
            } catch (ExecutionException e) {
                assertThat(e.getCause()).isInstanceOf(InsufficientFundsException.class);
                rejected++;
            }
        }

        assertThat(succeeded).isEqualTo(5);
        assertThat(rejected).isEqualTo(5);
        var balance = jdbc.sql("SELECT available, reserved FROM cash_balances WHERE account_id = ?")
                .param(accountId)
                .query((rs, n) -> new BigDecimal[] {rs.getBigDecimal(1), rs.getBigDecimal(2)})
                .single();
        assertThat(balance[0]).isEqualByComparingTo("0");       // compareTo semantics: 0 == 0.0000
        assertThat(balance[1]).isEqualByComparingTo("1000");

        // The ledger agrees with the projection: exactly 5 RESERVE journals were booked.
        var reservedInLedger = jdbc.sql("""
                        SELECT COALESCE(-SUM(p.amount), 0) FROM postings p
                        JOIN ledger_accounts la USING (ledger_account_id)
                        WHERE la.account_id = ? AND la.kind = 'CUSTOMER_CASH_RESERVED'
                        """)
                .param(accountId).query(BigDecimal.class).single();
        assertThat(reservedInLedger).isEqualByComparingTo("1000");
    }

    @Test
    void retryOfTheSameOrderIsIdempotent() {
        var accountId = TestData.accountWithCash(jdbc, new BigDecimal("1000.00"));
        var orderId = UUID.randomUUID();

        assertThat(service.reserveForOrder(accountId, orderId, Money.of("300.00", "EUR")))
                .isEqualTo(ReservationResult.RESERVED);
        assertThat(service.reserveForOrder(accountId, orderId, Money.of("300.00", "EUR")))
                .isEqualTo(ReservationResult.ALREADY_RESERVED);

        var available = jdbc.sql("SELECT available FROM cash_balances WHERE account_id = ?")
                .param(accountId).query(BigDecimal.class).single();
        assertThat(available).isEqualByComparingTo("700");
        var events = jdbc.sql("SELECT count(*) FROM outbox WHERE aggregate_id = ? AND event_type = 'CashReserved'")
                .param(accountId.toString()).query(Long.class).single();
        assertThat(events).isEqualTo(1L);                        // one event, not two
    }

    @Test
    void rejectedReservationLeavesNoTrace() {
        var accountId = TestData.accountWithCash(jdbc, new BigDecimal("100.00"));
        var orderId = UUID.randomUUID();

        assertThatThrownBy(() -> service.reserveForOrder(accountId, orderId, Money.of("100.01", "EUR")))
                .isInstanceOf(InsufficientFundsException.class);

        // The journal row inserted before the failed UPDATE was rolled back with the transaction.
        var journals = jdbc.sql("SELECT count(*) FROM journal_entries WHERE reference_id = ?")
                .param(orderId).query(Long.class).single();
        assertThat(journals).isZero();
    }
}
