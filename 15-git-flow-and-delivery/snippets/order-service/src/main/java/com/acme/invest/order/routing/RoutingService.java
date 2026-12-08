package com.acme.invest.order.routing;

import com.acme.invest.order.flags.FeatureFlags;
import com.acme.invest.order.flags.Flag;
import com.acme.invest.order.flags.FlagContext;
import com.acme.invest.order.routing.OrderRouter.OrderToRoute;
import com.acme.invest.order.routing.OrderRouter.RoutingDecision;

/**
 * Deploy != release: SmartOrderRouter is deployed to production with every build, but only
 * RELEASED to the accounts the flag selects (staff first, then 1% of ES accounts, then 10%...).
 *
 * Rules that keep this safe:
 *  - Evaluate the flag ONCE per order, at the decision point, and record which path was taken
 *    (routedBy) so support and audit can explain what happened to a given order.
 *  - Both paths stay tested until the flag is removed (CI runs the suite with flag on and off).
 *  - Removal is part of the feature: delete the flag, LegacyRouter and this branch in one PR.
 *
 * In Spring this is a @Service with constructor injection; kept framework-free here.
 */
public final class RoutingService {

    private final FeatureFlags flags;
    private final OrderRouter legacy;
    private final OrderRouter smart;

    public RoutingService(FeatureFlags flags, LegacyRouter legacy, SmartOrderRouter smart) {
        this.flags = flags;
        this.legacy = legacy;
        this.smart = smart;
    }

    public RoutingDecision route(OrderToRoute order) {
        // Ops kill switch: on-call can stop new order placement without a deploy (e.g. venue outage).
        if (!flags.isEnabled(Flag.ORDER_PLACEMENT_ENABLED)) {
            throw new OrderPlacementSuspendedException(order.orderId());
        }
        var ctx = new FlagContext(order.accountId(), order.countryCode());
        var router = flags.isEnabled(Flag.SMART_ORDER_ROUTING, ctx) ? smart : legacy;
        return router.route(order);
    }

    public static final class OrderPlacementSuspendedException extends RuntimeException {
        public OrderPlacementSuspendedException(String orderId) {
            super("Order placement temporarily suspended; order " + orderId + " not routed");
        }
    }
}
