package com.acme.invest.order.domain.model;

import com.acme.invest.order.domain.event.OrderEvent;
import com.acme.invest.order.domain.event.OrderPlaced;
import com.acme.invest.order.domain.exception.IllegalOrderStateException;
import com.acme.invest.order.domain.exception.InsufficientBuyingPowerException;
import com.acme.invest.order.domain.exception.InsufficientPositionException;
import com.acme.invest.order.domain.exception.InvalidOrderException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Aggregate root of the order-service. A RICH domain model: the invariants and the state
 * machine live here, not in a service. Plain Java: no @Entity, no Spring, no Jackson.
 *
 * Rules enforced here (so every caller gets them for free):
 *  - LIMIT orders need a positive limit price; MARKET orders must not have one.
 *  - quantity > 0
 *  - only legal status transitions happen
 *  - a BUY needs enough cash for the estimated notional, a SELL needs enough sellable units
 */
public final class Order {

    /** MARKET orders have no price: reserve last price + a buffer to absorb slippage. */
    static final BigDecimal MARKET_ORDER_BUFFER = new BigDecimal("1.05");

    private final OrderId id;
    private final AccountId accountId;
    private final Isin isin;
    private final Side side;
    private final OrderType type;
    private final Quantity quantity;
    private final Money limitPrice;          // null for MARKET
    private final Instant createdAt;
    private OrderStatus status;
    private final Long version;              // optimistic-lock token, opaque to the domain (null = never persisted)

    // Events raised by behaviour, collected and drained by the application service after persisting.
    private final List<OrderEvent> pendingEvents = new ArrayList<>();

    private Order(OrderId id, AccountId accountId, Isin isin, Side side, OrderType type, Quantity quantity,
                  Money limitPrice, OrderStatus status, Instant createdAt, Long version) {
        this.id = Objects.requireNonNull(id);
        this.accountId = Objects.requireNonNull(accountId);
        this.isin = Objects.requireNonNull(isin);
        this.side = Objects.requireNonNull(side);
        this.type = Objects.requireNonNull(type);
        this.quantity = Objects.requireNonNull(quantity);
        this.limitPrice = limitPrice;
        this.status = Objects.requireNonNull(status);
        this.createdAt = Objects.requireNonNull(createdAt);
        this.version = version;
    }

    /** Factory for a brand-new order: enforces creation invariants. */
    public static Order newOrder(OrderId id, AccountId accountId, Isin isin, Side side, OrderType type,
                                 Quantity quantity, Money limitPrice, Instant now) {
        if (!quantity.isPositive()) {
            throw new InvalidOrderException("Quantity must be positive");
        }
        switch (type) {
            case LIMIT -> {
                if (limitPrice == null || !limitPrice.isPositive()) {
                    throw new InvalidOrderException("LIMIT order requires a positive limit price");
                }
            }
            case MARKET -> {
                if (limitPrice != null) {
                    throw new InvalidOrderException("MARKET order must not carry a limit price");
                }
            }
        }
        return new Order(id, accountId, isin, side, type, quantity, limitPrice, OrderStatus.NEW, now, null);
    }

    /**
     * Rehydration from storage: no creation rules, no events (the facts already happened).
     * Used only by the persistence adapter's mapper.
     */
    public static Order rehydrate(OrderId id, AccountId accountId, Isin isin, Side side, OrderType type,
                                  Quantity quantity, Money limitPrice, OrderStatus status,
                                  Instant createdAt, Long version) {
        return new Order(id, accountId, isin, side, type, quantity, limitPrice, status, createdAt, version);
    }

    /**
     * Pre-trade check. The caller supplies the data (buying power, reference price) it fetched
     * through ports; the decision itself is domain logic and is unit-testable without mocks.
     *
     * @param referencePrice current price, required for MARKET orders, ignored for LIMIT orders
     */
    public void validate(BuyingPower buyingPower, Money referencePrice, Instant now) {
        transitionTo(OrderStatus.VALIDATED);
        switch (side) {
            case BUY -> {
                Money required = estimatedNotional(referencePrice);
                if (buyingPower.availableCash().isLessThan(required)) {
                    // Undo the transition so the aggregate is never left half-changed.
                    status = OrderStatus.NEW;
                    throw new InsufficientBuyingPowerException(id, required, buyingPower.availableCash());
                }
            }
            case SELL -> {
                if (buyingPower.sellableQuantity().isLessThan(quantity)) {
                    status = OrderStatus.NEW;
                    throw new InsufficientPositionException(id, quantity, buyingPower.sellableQuantity());
                }
            }
        }
        pendingEvents.add(new OrderPlaced(id, accountId, isin, side, type, quantity, limitPrice, now));
    }

    /** Cash the order may consume: limit x qty, or (reference x buffer) x qty for MARKET. */
    public Money estimatedNotional(Money referencePrice) {
        return switch (type) {
            case LIMIT -> limitPrice.multiply(quantity.value());
            case MARKET -> {
                if (referencePrice == null) {
                    throw new InvalidOrderException("MARKET order needs a reference price to estimate notional");
                }
                yield referencePrice.multiply(MARKET_ORDER_BUFFER).multiply(quantity.value());
            }
        };
    }

    public void cancel() {
        transitionTo(OrderStatus.CANCELLED);
        // a real implementation would raise OrderCancelled here
    }

    private void transitionTo(OrderStatus target) {
        if (!status.canTransitionTo(target)) {
            throw new IllegalOrderStateException(id, status, target);
        }
        status = target;
    }

    /** Returns and clears the events raised since the last call. */
    public List<OrderEvent> pullEvents() {
        var events = List.copyOf(pendingEvents);
        pendingEvents.clear();
        return events;
    }

    public OrderId id() { return id; }
    public AccountId accountId() { return accountId; }
    public Isin isin() { return isin; }
    public Side side() { return side; }
    public OrderType type() { return type; }
    public Quantity quantity() { return quantity; }
    public Optional<Money> limitPrice() { return Optional.ofNullable(limitPrice); }
    public OrderStatus status() { return status; }
    public Instant createdAt() { return createdAt; }
    public Long version() { return version; }
}
