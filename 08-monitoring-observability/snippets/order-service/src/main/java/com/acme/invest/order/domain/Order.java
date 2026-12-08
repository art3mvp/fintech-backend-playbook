package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.UUID;

/**
 * Minimal Order model used by the observability snippets. The full lifecycle lives in the
 * order-service chapter; here we only need what metrics, logs and traces refer to.
 */
public record Order(
        UUID orderId,
        String accountId,
        String isin,
        Side side,
        OrderType type,
        BigDecimal quantity,
        BigDecimal limitPrice,     // null for MARKET orders
        Currency currency,
        OrderStatus status,
        Instant createdAt) {

    public enum Side { BUY, SELL }

    public enum OrderType { MARKET, LIMIT }

    public enum OrderStatus { NEW, VALIDATED, ROUTED, PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED }

    /**
     * Rejection reasons are a closed set on purpose: they become a metric tag, and a free-text
     * reason (or an exception message) would explode metric cardinality.
     */
    public enum RejectionReason {
        INSUFFICIENT_FUNDS, INSUFFICIENT_POSITION, MARKET_CLOSED, INSTRUMENT_NOT_TRADABLE,
        PRICE_COLLAR_BREACHED, RISK_LIMIT, VENUE_REJECTED, OTHER
    }

    public Order {
        Objects.requireNonNull(orderId);
        Objects.requireNonNull(side);
        Objects.requireNonNull(type);
        Objects.requireNonNull(createdAt);
    }

    public Order withStatus(OrderStatus newStatus) {
        return new Order(orderId, accountId, isin, side, type, quantity, limitPrice, currency, newStatus, createdAt);
    }
}
