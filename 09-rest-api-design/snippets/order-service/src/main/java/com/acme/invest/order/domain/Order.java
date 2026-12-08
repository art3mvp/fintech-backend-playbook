package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Domain view of an order. Deliberately NOT the API DTO: the API shape is a public contract,
 * this record is free to change with the domain.
 *
 * @param version optimistic-locking counter; incremented on every state change and exposed as the ETag.
 */
public record Order(
        UUID orderId,
        String accountId,
        String isin,
        Side side,
        OrderType type,
        BigDecimal quantity,
        Money limitPrice,          // null for MARKET orders
        OrderStatus status,
        Instant createdAt,
        long version) {

    public Order {
        Objects.requireNonNull(orderId);
        Objects.requireNonNull(accountId);
        Objects.requireNonNull(isin);
        Objects.requireNonNull(side);
        Objects.requireNonNull(type);
        Objects.requireNonNull(quantity);
        Objects.requireNonNull(status);
        Objects.requireNonNull(createdAt);
        if (quantity.signum() <= 0) {
            throw new IllegalArgumentException("quantity must be positive");
        }
        if (type == OrderType.LIMIT && limitPrice == null) {
            throw new IllegalArgumentException("LIMIT order requires a limit price");
        }
        if (type == OrderType.MARKET && limitPrice != null) {
            throw new IllegalArgumentException("MARKET order must not carry a limit price");
        }
    }

    public enum Side { BUY, SELL }

    public enum OrderType { MARKET, LIMIT }

    public enum OrderStatus {
        NEW, VALIDATED, ROUTED, PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED;

        public boolean isTerminal() {
            return this == FILLED || this == CANCELLED || this == REJECTED;
        }

        /** Before routing, a cancel is purely local; after routing, the market must confirm it. */
        public boolean isAtMarket() {
            return this == ROUTED || this == PARTIALLY_FILLED;
        }
    }
}
