package com.acme.invest.order.testdata;

import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderStatus;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Test Data Builder: every field has a valid, boring default, and each test overrides only what
 * it is about. When Order gains a field, only this class changes, not 200 tests.
 *
 * <p>Trade-off: {@link #inStatus(OrderStatus)} builds the record directly instead of replaying the
 * lifecycle. That is fast and lets a test start "in the middle", but it trusts the record's own
 * invariants; the state-machine tests are what prove the transitions themselves.
 */
public final class OrderBuilder {

    public static final Instant DEFAULT_CREATED_AT = Instant.parse("2026-03-02T09:30:00Z");

    private String orderId = "ord-1";
    private String accountId = "acc-1";
    private String isin = "US0378331005";
    private Side side = Side.BUY;
    private OrderType type = OrderType.LIMIT;
    private BigDecimal quantity = new BigDecimal("10");
    private Money limitPrice = Money.of("150.00", "USD");
    private OrderStatus status = OrderStatus.NEW;
    private BigDecimal filledQuantity = BigDecimal.ZERO;
    private Instant createdAt = DEFAULT_CREATED_AT;

    private OrderBuilder() {}

    public static OrderBuilder anOrder() {
        return new OrderBuilder();
    }

    public OrderBuilder withId(String id)               { this.orderId = id; return this; }
    public OrderBuilder forAccount(String id)           { this.accountId = id; return this; }
    public OrderBuilder forIsin(String isin)            { this.isin = isin; return this; }
    public OrderBuilder selling()                       { this.side = Side.SELL; return this; }
    public OrderBuilder buying()                        { this.side = Side.BUY; return this; }
    public OrderBuilder withQuantity(String qty)        { this.quantity = new BigDecimal(qty); return this; }
    public OrderBuilder createdAt(Instant instant)      { this.createdAt = instant; return this; }

    public OrderBuilder limit(String price, String currency) {
        this.type = OrderType.LIMIT;
        this.limitPrice = Money.of(price, currency);
        return this;
    }

    public OrderBuilder market() {
        this.type = OrderType.MARKET;
        this.limitPrice = null;
        return this;
    }

    /** Keeps filledQuantity consistent with the requested status. */
    public OrderBuilder inStatus(OrderStatus status) {
        this.status = status;
        this.filledQuantity = switch (status) {
            case FILLED -> quantity;
            case PARTIALLY_FILLED -> quantity.divide(BigDecimal.TWO); // half filled is a sensible default
            default -> BigDecimal.ZERO;
        };
        return this;
    }

    public OrderBuilder withFilledQuantity(String filled) {
        this.filledQuantity = new BigDecimal(filled);
        return this;
    }

    public Order build() {
        return new Order(orderId, accountId, isin, side, type, quantity, limitPrice, status, filledQuantity, createdAt);
    }
}
