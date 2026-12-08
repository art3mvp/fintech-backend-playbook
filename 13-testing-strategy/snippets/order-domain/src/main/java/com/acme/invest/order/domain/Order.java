package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

/**
 * Immutable order aggregate. Every lifecycle method returns a new instance, which makes the
 * state machine trivial to test: no mocks, no Spring, just values in and values out.
 */
public record Order(
        String orderId,
        String accountId,
        String isin,
        Side side,
        OrderType type,
        BigDecimal quantity,
        Money limitPrice,          // null for MARKET orders
        OrderStatus status,
        BigDecimal filledQuantity,
        Instant createdAt) {

    public Order {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(isin, "isin");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        if (quantity == null || quantity.signum() <= 0) {
            throw new IllegalArgumentException("Quantity must be positive: " + quantity);
        }
        if (type == OrderType.LIMIT && (limitPrice == null || !limitPrice.isPositive())) {
            throw new IllegalArgumentException("LIMIT order needs a positive limit price");
        }
        if (type == OrderType.MARKET && limitPrice != null) {
            throw new IllegalArgumentException("MARKET order must not carry a limit price");
        }
        if (filledQuantity == null || filledQuantity.signum() < 0 || filledQuantity.compareTo(quantity) > 0) {
            throw new IllegalArgumentException("Filled quantity out of range: " + filledQuantity);
        }
    }

    /** The clock is a parameter so tests can pin "now" instead of asserting around Instant.now(). */
    public static Order place(String orderId, String accountId, String isin, Side side, OrderType type,
                              BigDecimal quantity, Money limitPrice, Clock clock) {
        return new Order(orderId, accountId, isin, side, type, quantity, limitPrice,
                OrderStatus.NEW, BigDecimal.ZERO, clock.instant());
    }

    public Order validate() { return moveTo(OrderStatus.VALIDATED); }
    public Order route()    { return moveTo(OrderStatus.ROUTED); }
    public Order cancel()   { return moveTo(OrderStatus.CANCELLED); }
    public Order reject()   { return moveTo(OrderStatus.REJECTED); }

    /** Applies an execution; decides between PARTIALLY_FILLED and FILLED from the cumulative quantity. */
    public Order applyFill(BigDecimal fillQuantity) {
        if (fillQuantity == null || fillQuantity.signum() <= 0) {
            throw new IllegalArgumentException("Fill quantity must be positive: " + fillQuantity);
        }
        var newFilled = filledQuantity.add(fillQuantity);
        if (newFilled.compareTo(quantity) > 0) {
            throw new IllegalArgumentException("Overfill: %s + %s > %s".formatted(filledQuantity, fillQuantity, quantity));
        }
        var target = newFilled.compareTo(quantity) == 0 ? OrderStatus.FILLED : OrderStatus.PARTIALLY_FILLED;
        requireTransition(target);
        return new Order(orderId, accountId, isin, side, type, quantity, limitPrice, target, newFilled, createdAt);
    }

    public BigDecimal remainingQuantity() {
        return quantity.subtract(filledQuantity);
    }

    private Order moveTo(OrderStatus target) {
        requireTransition(target);
        return new Order(orderId, accountId, isin, side, type, quantity, limitPrice, target, filledQuantity, createdAt);
    }

    private void requireTransition(OrderStatus target) {
        if (!status.canTransitionTo(target)) {
            throw new IllegalOrderTransitionException(orderId, status, target);
        }
    }
}
