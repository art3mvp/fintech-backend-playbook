package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * Domain order. Persistence concerns (PK/SK, GSI keys, version) live in OrderItem, not here,
 * so the single-table key scheme can change without touching the domain.
 *
 * @param quantity  BigDecimal because the broker supports fractional shares
 * @param limitPrice null for MARKET orders
 */
public record Order(
        String orderId,
        String accountId,
        String isin,
        Side side,
        OrderType type,
        BigDecimal quantity,
        Money limitPrice,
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
            throw new IllegalArgumentException("quantity must be > 0");
        }
        if (type == OrderType.LIMIT && limitPrice == null) {
            throw new IllegalArgumentException("LIMIT order needs a limitPrice");
        }
        filledQuantity = filledQuantity == null ? BigDecimal.ZERO : filledQuantity;
    }

    public Order withStatus(OrderStatus next) {
        if (!status.canTransitionTo(next)) {
            throw new IllegalStateException(status + " -> " + next + " is not allowed");
        }
        return new Order(orderId, accountId, isin, side, type, quantity, limitPrice, next, filledQuantity, createdAt);
    }
}
