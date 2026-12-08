package com.acme.invest.order.persistence;

import com.acme.invest.order.domain.OrderEntity;
import com.acme.invest.order.domain.OrderSide;
import com.acme.invest.order.domain.OrderStatus;
import com.acme.invest.support.AbstractPostgresIT;
import com.acme.invest.support.TestData;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderRepositoryIT extends AbstractPostgresIT {

    @Autowired OrderRepository orders;
    @Autowired JdbcClient jdbc;
    @Autowired TransactionTemplate tx;

    private OrderEntity newOrder(UUID accountId, UUID instrumentId, Instant createdAt) {
        return OrderEntity.newLimitOrder(UUID.randomUUID(), accountId, instrumentId,
                "c-" + UUID.randomUUID(), OrderSide.BUY, new BigDecimal("10"), new BigDecimal("101.50"),
                "EUR", createdAt);
    }

    @Test
    void staleUpdateIsRejectedByVersionCheck() {
        var accountId = TestData.accountWithCash(jdbc, BigDecimal.TEN);
        var order = orders.save(newOrder(accountId, TestData.instrument(jdbc), Instant.now()));

        // Two "users" load the same version 0 in separate transactions (detached copies).
        var copyA = orders.findById(order.getOrderId()).orElseThrow();
        var copyB = orders.findById(order.getOrderId()).orElseThrow();

        copyA.transitionTo(OrderStatus.VALIDATED, Instant.now());
        orders.save(copyA);                                   // UPDATE ... WHERE version = 0 -> 1 row, version = 1

        copyB.transitionTo(OrderStatus.CANCELLED, Instant.now());
        assertThatThrownBy(() -> orders.save(copyB))          // merge sees version 0 vs DB version 1
                .isInstanceOf(ObjectOptimisticLockingFailureException.class);
    }

    @Test
    void keysetPaginationReturnsEveryRowExactlyOnce() {
        var accountId = TestData.accountWithCash(jdbc, BigDecimal.TEN);
        var instrumentId = TestData.instrument(jdbc);
        var base = Instant.parse("2026-12-01T10:00:00Z");
        tx.executeWithoutResult(s -> {
            for (int i = 0; i < 25; i++) {
                // Pairs of identical timestamps on purpose: the order_id tie-breaker must handle them.
                orders.save(newOrder(accountId, instrumentId, base.plus(i / 2, ChronoUnit.SECONDS)));
            }
        });

        List<UUID> seen = new ArrayList<>();
        var page = orders.findFirstPage(accountId, 10);
        while (!page.isEmpty()) {
            page.forEach(o -> seen.add(o.getOrderId()));
            var last = page.getLast();                        // Java 21 SequencedCollection
            page = orders.findPageAfter(accountId, last.getCreatedAt(), last.getOrderId(), 10);
        }

        assertThat(seen).hasSize(25);
        assertThat(new HashSet<>(seen)).hasSize(25);         // no duplicates, nothing skipped
    }
}
