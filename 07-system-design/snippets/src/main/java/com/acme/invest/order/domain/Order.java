package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable order aggregate. {@link #apply} returns a new instance, which makes the state
 * machine trivially testable: given(order).when(event).then(expectedOrder).
 *
 * Quantities are BigDecimal because fractional shares exist (e.g. 0.125 of a share).
 * {@code version} is used for optimistic locking when persisting (UPDATE ... WHERE version = ?).
 */
public record Order(
        UUID orderId,
        UUID accountId,
        String isin,
        Side side,
        OrderType type,
        BigDecimal quantity,
        BigDecimal limitPrice,          // null for MARKET orders
        OrderStatus status,
        BigDecimal filledQuantity,
        BigDecimal averageFillPrice,    // null until the first fill
        String rejectReason,
        long version,
        Instant createdAt) {

    public enum Side { BUY, SELL }

    public enum OrderType { MARKET, LIMIT }

    public Order {
        Objects.requireNonNull(orderId);
        Objects.requireNonNull(status);
        if (type == OrderType.LIMIT && limitPrice == null) {
            throw new IllegalArgumentException("LIMIT order requires limitPrice");
        }
        if (type == OrderType.MARKET && limitPrice != null) {
            throw new IllegalArgumentException("MARKET order must not carry limitPrice");
        }
    }

    public static Order placed(UUID orderId, UUID accountId, String isin, Side side, OrderType type,
                               BigDecimal quantity, BigDecimal limitPrice, Instant now) {
        return new Order(orderId, accountId, isin, side, type, quantity, limitPrice,
                OrderStatus.NEW, BigDecimal.ZERO, null, null, 0L, now);
    }

    public BigDecimal remainingQuantity() {
        return quantity.subtract(filledQuantity);
    }

    /** Pattern matching over the sealed hierarchy: exhaustive, no default branch needed. */
    public Order apply(OrderEvent event) {
        return switch (event) {
            case OrderEvent.Validated v -> moveTo(OrderStatus.VALIDATED, rejectReason);
            case OrderEvent.Rejected r -> moveTo(OrderStatus.REJECTED, r.reason());
            case OrderEvent.Routed r -> moveTo(OrderStatus.ROUTED, rejectReason);
            case OrderEvent.Cancelled c -> moveTo(OrderStatus.CANCELLED, rejectReason);
            case OrderEvent.Filled f -> applyFill(f);
        };
    }

    private Order applyFill(OrderEvent.Filled fill) {
        BigDecimal newFilled = filledQuantity.add(fill.quantity());
        if (newFilled.compareTo(quantity) > 0) {
            // Overfill = venue bug or duplicated fill with a new id. Never absorb silently: alert + manual review.
            throw new IllegalStateException("overfill on order " + orderId + ": " + newFilled + " > " + quantity);
        }
        OrderStatus target = newFilled.compareTo(quantity) == 0 ? OrderStatus.FILLED : OrderStatus.PARTIALLY_FILLED;
        requireTransition(target);

        // Volume-weighted average price: (oldAvg * oldQty + px * qty) / newQty
        BigDecimal notionalSoFar = averageFillPrice == null ? BigDecimal.ZERO : averageFillPrice.multiply(filledQuantity);
        BigDecimal newAvg = notionalSoFar.add(fill.price().multiply(fill.quantity()))
                .divide(newFilled, 8, RoundingMode.HALF_EVEN); // 8 dp internal precision; round only for display

        return new Order(orderId, accountId, isin, side, type, quantity, limitPrice,
                target, newFilled, newAvg, rejectReason, version + 1, createdAt);
    }

    private Order moveTo(OrderStatus target, String reason) {
        requireTransition(target);
        return new Order(orderId, accountId, isin, side, type, quantity, limitPrice,
                target, filledQuantity, averageFillPrice, reason, version + 1, createdAt);
    }

    private void requireTransition(OrderStatus target) {
        if (!status.canTransitionTo(target)) {
            throw new IllegalOrderTransitionException(orderId, status, target);
        }
    }

    public static final class IllegalOrderTransitionException extends RuntimeException {
        public IllegalOrderTransitionException(UUID orderId, OrderStatus from, OrderStatus to) {
            super("order %s: illegal transition %s -> %s".formatted(orderId, from, to));
        }
    }
}
