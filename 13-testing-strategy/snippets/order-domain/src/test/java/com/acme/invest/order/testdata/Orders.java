package com.acme.invest.order.testdata;

import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderStatus;

import static com.acme.invest.order.testdata.OrderBuilder.anOrder;

/**
 * Object Mother: named, reusable scenarios built on top of the builder. Keep it small; once it has
 * 40 near-identical factory methods, tests should go back to using the builder directly.
 */
public final class Orders {

    private Orders() {}

    public static Order newLimitBuy() {
        return anOrder().build();
    }

    public static Order routedLimitBuy() {
        return anOrder().inStatus(OrderStatus.ROUTED).build();
    }

    public static Order partiallyFilled(String filled) {
        return anOrder().inStatus(OrderStatus.PARTIALLY_FILLED).withFilledQuantity(filled).build();
    }

    public static Order inStatus(OrderStatus status) {
        return anOrder().inStatus(status).build();
    }
}
