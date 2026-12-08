package com.acme.invest.order;

import com.acme.invest.common.events.EventEnvelope;
import com.acme.invest.common.money.Money;
import com.acme.invest.order.events.OrderEvent.OrderPlaced;
import com.acme.invest.order.events.OrderEvent.OrderType;
import com.acme.invest.order.events.OrderEvent.Side;
import com.acme.invest.order.outbox.OutboxWriter;
import com.acme.invest.order.saga.PlaceOrderSaga;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.UUID;

/**
 * Entry point for placing an order. ONE database transaction writes:
 * the order row, the OrderPlaced event (outbox) and the saga's first command (outbox).
 * Either all three exist or none does. Kafka is not touched here.
 */
@Service
public class OrderCommandService {

    private final OrderRepository orders;
    private final OutboxWriter outbox;
    private final PlaceOrderSaga saga;
    private final Clock clock;

    public OrderCommandService(OrderRepository orders, OutboxWriter outbox, PlaceOrderSaga saga, Clock clock) {
        this.orders = orders;
        this.outbox = outbox;
        this.saga = saga;
        this.clock = clock;
    }

    public record PlaceOrder(UUID idempotencyKey, UUID accountId, String isin, Side side, OrderType type,
                             BigDecimal quantity, Money limitPrice, Money estimatedCost) {
    }

    @Transactional
    public UUID placeOrder(PlaceOrder cmd) {
        // The client-supplied idempotency key becomes the orderId: a retried HTTP request hits the
        // primary key instead of creating a second order (see the REST/API chapter).
        UUID orderId = cmd.idempotencyKey();
        if (orders.existsById(orderId)) {
            return orderId;
        }
        var now = clock.instant();
        var order = orders.saveAndFlush(new OrderEntity(orderId, cmd.accountId(), cmd.isin(), cmd.side(), cmd.type(),
                cmd.quantity(), cmd.limitPrice() == null ? null : cmd.limitPrice().amount(),
                cmd.estimatedCost().currency().getCurrencyCode(), now));

        var placed = EventEnvelope.root("OrderPlaced", 1, now, "order-service",
                new OrderPlaced(orderId, cmd.accountId(), cmd.isin(), cmd.side(), cmd.type(),
                        cmd.quantity(), cmd.limitPrice(), cmd.estimatedCost()));

        outbox.append("orders.v1", cmd.accountId().toString(), "Order", orderId.toString(),
                order.getVersion(), placed);
        saga.start(order, placed);
        return orderId;
    }
}
