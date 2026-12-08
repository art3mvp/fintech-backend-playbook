package com.acme.invest.order.adapter.kafka;

import com.acme.invest.order.adapter.persistence.OrderJpaRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;

/**
 * Consumes fills from executions.v1 (at-least-once). Idempotency: the execution id is inserted in
 * processed_executions in the SAME transaction as the order update; a redelivered message hits the
 * primary key and is skipped. Under test in ExecutionEventsKafkaIT.
 */
@Component
class ExecutionEventListener {

    record ExecutionEvent(String executionId, String orderId, BigDecimal quantity, BigDecimal price, String currency,
                          Instant executedAt) {}

    private final OrderJpaRepository orders;
    private final JdbcClient jdbc;
    private final Clock clock;

    ExecutionEventListener(OrderJpaRepository orders, JdbcClient jdbc, Clock clock) {
        this.orders = orders;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @KafkaListener(topics = "executions.v1", groupId = "order-service")
    @Transactional
    void on(ExecutionEvent event) {
        int inserted = jdbc.sql("""
                        INSERT INTO processed_executions (execution_id, order_id, processed_at)
                        VALUES (:executionId, :orderId, :now)
                        ON CONFLICT (execution_id) DO NOTHING
                        """)
                .param("executionId", event.executionId())
                .param("orderId", event.orderId())
                .param("now", java.sql.Timestamp.from(clock.instant()))
                .update();
        if (inserted == 0) {
            return; // duplicate delivery: already applied
        }
        var order = orders.findById(event.orderId()).orElseThrow();
        // In the real service this goes through the domain Order.applyFill(...) to enforce the state machine
        var filled = order.getFilledQuantity().add(event.quantity());
        order.setFilledQuantity(filled);
        order.setStatus(filled.compareTo(order.getQuantity()) == 0 ? "FILLED" : "PARTIALLY_FILLED");
    }
}
