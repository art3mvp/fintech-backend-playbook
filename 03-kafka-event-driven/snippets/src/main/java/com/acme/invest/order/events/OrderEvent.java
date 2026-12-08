package com.acme.invest.order.events;

import com.acme.invest.common.money.Money;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Events published by order-service on {@code orders.v1} (key = accountId).
 *
 * <p>Sealed so that consumers written with pattern-matching switch get a compile error when a new
 * event type is added, instead of silently ignoring it. The JSON type id is the logical event name,
 * never the Java class name (class names are an implementation detail and break on refactors).
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = OrderEvent.OrderPlaced.class, name = "OrderPlaced"),
        @JsonSubTypes.Type(value = OrderEvent.OrderCancelled.class, name = "OrderCancelled"),
        @JsonSubTypes.Type(value = OrderEvent.OrderRejected.class, name = "OrderRejected")
})
public sealed interface OrderEvent {

    UUID orderId();

    UUID accountId();

    enum Side { BUY, SELL }

    enum OrderType { MARKET, LIMIT }

    /** Event-carried state: enough data that consumers do not need to call order-service back. */
    record OrderPlaced(UUID orderId, UUID accountId, String isin, Side side, OrderType type,
                       BigDecimal quantity, Money limitPrice /* null for MARKET */,
                       Money estimatedCost) implements OrderEvent {
    }

    record OrderCancelled(UUID orderId, UUID accountId, String reason) implements OrderEvent {
    }

    record OrderRejected(UUID orderId, UUID accountId, String reasonCode) implements OrderEvent {
    }
}
