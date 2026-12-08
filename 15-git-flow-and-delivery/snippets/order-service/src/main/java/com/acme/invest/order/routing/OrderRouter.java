package com.acme.invest.order.routing;

/** Decides which execution venue an order goes to. */
public sealed interface OrderRouter permits LegacyRouter, SmartOrderRouter {

    RoutingDecision route(OrderToRoute order);

    record OrderToRoute(String orderId, String accountId, String countryCode, String isin) {}

    record RoutingDecision(String orderId, String venue, String routedBy) {}
}
