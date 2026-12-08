package com.acme.invest.order.app;

import com.acme.invest.order.config.OrderServiceProperties;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderPlacedEvent;
import com.acme.invest.order.domain.OrderRepository;
import com.acme.invest.order.domain.OrderStatus;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * The transactional boundary. Every public method is one short unit of work, called through the
 * Spring proxy from another bean (OrderService, ExecutionsListener, ExpireStaleOrdersJob).
 */
@Component
public class OrderWriter {

    private final OrderRepository orders;
    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;
    private final OrderServiceProperties props;
    private final Clock clock;

    public OrderWriter(OrderRepository orders, JdbcClient jdbc, ApplicationEventPublisher events,
                       OrderServiceProperties props, Clock clock) {
        this.orders = orders;
        this.jdbc = jdbc;
        this.events = events;
        this.props = props;
        this.clock = clock;
    }

    @Transactional
    public Order saveNew(PlaceOrderCommand cmd) {
        // Soft limit: two concurrent requests can both pass this count. If it must be hard,
        // lock the account row (SELECT ... FOR UPDATE) or enforce it in the DB.
        long open = orders.countByAccountIdAndStatusIn(cmd.accountId(), OrderStatus.OPEN);
        if (open >= props.limits().maxOpenOrdersPerAccount()) {
            throw new OrderRejectedException("TOO_MANY_OPEN_ORDERS", "Open order limit reached");
        }
        Instant now = clock.instant();
        Order order = Order.newOrder(cmd.accountId(), cmd.isin(), cmd.side(), cmd.type(),
                cmd.quantity(), cmd.limitPrice(), cmd.currency(), now);
        order.transitionTo(OrderStatus.VALIDATED);
        orders.save(order);
        // Published now, DELIVERED to @TransactionalEventListener(AFTER_COMMIT) only if this tx commits.
        events.publishEvent(OrderPlacedEvent.from(order, now));
        return order;
    }

    @Transactional
    public Order cancel(UUID orderId, UUID accountId) {
        Order order = orders.findByOrderIdAndAccountId(orderId, accountId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
        if (!OrderStatus.OPEN.contains(order.getStatus())) {
            throw new OrderRejectedException("NOT_CANCELLABLE", "Order is " + order.getStatus());
        }
        order.transitionTo(OrderStatus.CANCELLED);
        // No save(): the entity is managed, dirty checking flushes the UPDATE at commit.
        // @Version turns a concurrent fill into ObjectOptimisticLockingFailureException (409 / retry).
        return order;
    }

    /**
     * Idempotent consumer: Kafka is at-least-once, so the same execution can arrive twice.
     * The dedupe insert and the order update share ONE transaction (same DataSource: JpaTransactionManager
     * exposes its JDBC connection to JdbcClient), so they commit or roll back together.
     */
    @Transactional
    public void applyFill(ExecutionEventV1 execution) {
        int inserted = jdbc.sql("""
                        INSERT INTO processed_executions (execution_id, processed_at)
                        VALUES (:id, :at) ON CONFLICT (execution_id) DO NOTHING
                        """)
                .param("id", execution.executionId())
                .param("at", java.sql.Timestamp.from(clock.instant()))
                .update();
        if (inserted == 0) {
            return; // duplicate delivery, already applied
        }
        Order order = orders.findById(execution.orderId())
                .orElseThrow(() -> new OrderNotFoundException(execution.orderId()));
        order.applyFill(execution.filledQuantity());
    }

    @Transactional
    public int expireLimitOrdersCreatedBefore(Instant cutoff) {
        return orders.expireLimitOrdersCreatedBefore(cutoff, OrderStatus.OPEN);
    }
}
