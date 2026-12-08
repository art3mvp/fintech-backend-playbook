package com.acme.invest.order.routing;

/** Current behaviour: every order goes to the primary listing venue. */
public final class LegacyRouter implements OrderRouter {
    @Override
    public RoutingDecision route(OrderToRoute order) {
        return new RoutingDecision(order.orderId(), "PRIMARY", "legacy");
    }
}
