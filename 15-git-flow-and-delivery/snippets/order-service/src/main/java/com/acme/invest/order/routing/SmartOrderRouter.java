package com.acme.invest.order.routing;

/**
 * New behaviour, merged to the main line while incomplete and hidden behind a flag.
 * (Stub: a real one would compare venue quotes and fees.)
 */
public final class SmartOrderRouter implements OrderRouter {
    @Override
    public RoutingDecision route(OrderToRoute order) {
        var venue = order.isin().startsWith("US") ? "US-BEST-EX" : "EU-BEST-EX";
        return new RoutingDecision(order.orderId(), venue, "smart");
    }
}
