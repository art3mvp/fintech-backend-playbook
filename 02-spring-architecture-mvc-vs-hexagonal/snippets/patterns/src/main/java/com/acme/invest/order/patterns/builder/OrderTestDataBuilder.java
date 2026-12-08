package com.acme.invest.order.patterns.builder;

import com.acme.invest.order.domain.model.AccountId;
import com.acme.invest.order.domain.model.Isin;
import com.acme.invest.order.domain.model.Money;
import com.acme.invest.order.domain.model.Order;
import com.acme.invest.order.domain.model.OrderId;
import com.acme.invest.order.domain.model.OrderType;
import com.acme.invest.order.domain.model.Quantity;
import com.acme.invest.order.domain.model.Side;

import java.time.Instant;

/**
 * BUILDER, in its most valuable Spring-codebase form: the TEST DATA BUILDER. Sensible defaults,
 * override only what the test is about, so each test states its intent:
 *   anOrder().market().quantity("3").build()
 *
 * Production builders: RestClient.builder(), MockMvc request builders, UriComponentsBuilder.
 * Lombok @Builder on JPA entities or domain objects is a smell: it bypasses the invariants a
 * factory/constructor enforces (you can build a LIMIT order with no price).
 */
public final class OrderTestDataBuilder {

    private AccountId accountId = new AccountId("ACC-1");
    private Isin isin = new Isin("US0378331005");
    private Side side = Side.BUY;
    private OrderType type = OrderType.LIMIT;
    private Quantity quantity = Quantity.of("10");
    private Money limitPrice = Money.of("150.00", "USD");
    private Instant createdAt = Instant.parse("2026-03-02T09:30:00Z");

    private OrderTestDataBuilder() {
    }

    public static OrderTestDataBuilder anOrder() {
        return new OrderTestDataBuilder();
    }

    public OrderTestDataBuilder sell() { this.side = Side.SELL; return this; }

    public OrderTestDataBuilder market() { this.type = OrderType.MARKET; this.limitPrice = null; return this; }

    public OrderTestDataBuilder limit(String price, String ccy) {
        this.type = OrderType.LIMIT;
        this.limitPrice = Money.of(price, ccy);
        return this;
    }

    public OrderTestDataBuilder quantity(String qty) { this.quantity = Quantity.of(qty); return this; }

    public OrderTestDataBuilder account(String id) { this.accountId = new AccountId(id); return this; }

    public OrderTestDataBuilder isin(String value) { this.isin = new Isin(value); return this; }

    /** Goes through the real factory: the builder cannot create an invalid Order. */
    public Order build() {
        return Order.newOrder(OrderId.newId(), accountId, isin, side, type, quantity, limitPrice, createdAt);
    }
}
