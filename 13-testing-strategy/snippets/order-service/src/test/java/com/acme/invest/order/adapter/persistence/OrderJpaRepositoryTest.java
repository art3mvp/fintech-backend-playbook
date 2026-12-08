package com.acme.invest.order.adapter.persistence;

import com.acme.invest.order.testsupport.PostgresContainerConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * JPA slice against REAL PostgreSQL (not H2): Flyway migrations, numeric precision, CHECK
 * constraints and query semantics are exactly production's. H2 "compatibility modes" hide
 * differences in exactly these areas.
 *
 * <p>ddl-auto=validate makes Hibernate fail the context if the entity and the Flyway schema
 * disagree, which is a free schema-drift test.
 * <p>@DataJpaTest wraps each test in a transaction that is rolled back: fast isolation, but it
 * also means nothing is ever committed. Commit-time behaviour (constraints deferred to commit,
 * optimistic locking across transactions) needs explicit flushes or a TransactionTemplate.
 */
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE) // keep the container, do not swap in H2
@Import(PostgresContainerConfig.class)
class OrderJpaRepositoryTest {

    @Autowired OrderJpaRepository repository;
    @Autowired TestEntityManager em;

    private static final Instant T0 = Instant.parse("2026-03-02T09:30:00Z");

    @Test
    void round_trips_decimals_without_losing_precision() {
        repository.save(order("ord-1", "acc-1", "0.123456", "1234.5678", "NEW", T0));
        em.flush();
        em.clear(); // force a real SELECT instead of returning the cached entity

        var loaded = repository.findById("ord-1").orElseThrow();

        assertThat(loaded.getQuantity()).isEqualByComparingTo("0.123456");
        assertThat(loaded.getLimitPrice()).isEqualByComparingTo("1234.5678");
    }

    @Test
    void finds_open_orders_of_an_account_newest_first() {
        repository.saveAll(List.of(
                order("ord-1", "acc-1", "1", "10.00", "ROUTED", T0),
                order("ord-2", "acc-1", "1", "10.00", "FILLED", T0.plusSeconds(1)),
                order("ord-3", "acc-1", "1", "10.00", "NEW", T0.plusSeconds(2)),
                order("ord-4", "acc-2", "1", "10.00", "NEW", T0.plusSeconds(3))));
        em.flush();

        var open = repository.findByAccountIdAndStatusInOrderByCreatedAtDesc("acc-1", List.of("NEW", "ROUTED"));

        assertThat(open).extracting(OrderEntity::getOrderId).containsExactly("ord-3", "ord-1");
    }

    @Test
    void database_check_constraint_rejects_an_overfill_even_if_the_code_has_a_bug() {
        var entity = order("ord-1", "acc-1", "10", "10.00", "ROUTED", T0);
        entity.setFilledQuantity(new BigDecimal("11"));

        // flush() pushes the INSERT now; without it the violation would surface only at commit,
        // which never happens in a rolled-back @DataJpaTest
        assertThatThrownBy(() -> repository.saveAndFlush(entity))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED) // opt out of the per-test rollback: we need real commits
    void concurrent_updates_of_the_same_order_are_detected(@Autowired TransactionTemplate tx) {
        try {
            // Two "users" load version 0, both modify, the second commit must fail.
            tx.executeWithoutResult(s -> repository.save(order("ord-9", "acc-1", "10", "10.00", "ROUTED", T0)));
            var first = tx.execute(s -> repository.findById("ord-9").orElseThrow());
            var second = tx.execute(s -> repository.findById("ord-9").orElseThrow());

            first.setStatus("CANCELLED");
            tx.executeWithoutResult(s -> repository.save(first)); // version 0 -> 1

            second.setStatus("PARTIALLY_FILLED");                 // still thinks it is version 0
            assertThatThrownBy(() -> tx.executeWithoutResult(s -> repository.save(second)))
                    .isInstanceOf(ObjectOptimisticLockingFailureException.class);
        } finally {
            tx.executeWithoutResult(s -> repository.deleteById("ord-9")); // committed data: clean up ourselves
        }
    }

    private static OrderEntity order(String id, String account, String qty, String limit, String status, Instant createdAt) {
        return new OrderEntity(id, account, "US0378331005", "BUY", "LIMIT",
                new BigDecimal(qty), new BigDecimal(limit), "USD", status, createdAt);
    }
}
