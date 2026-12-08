package com.acme.invest.order.routing;

import com.acme.invest.order.flags.Flag;
import com.acme.invest.order.flags.InMemoryFeatureFlags;
import com.acme.invest.order.flags.RolloutRule;
import com.acme.invest.order.routing.OrderRouter.OrderToRoute;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Runnable demo: progressive rollout of smart routing, then the kill switch. */
public final class FlagRolloutDemo {

    public static void main(String[] args) {
        var flags = new InMemoryFeatureFlags(Map.of(
                Flag.ORDER_PLACEMENT_ENABLED, RolloutRule.on(),
                // Stage 1: Spain only, staff account allow-listed, 10% of other ES accounts
                Flag.SMART_ORDER_ROUTING, new RolloutRule(true, Set.of("ES"), Set.of("ACC-STAFF-1"), 10)));
        var service = new RoutingService(flags, new LegacyRouter(), new SmartOrderRouter());

        System.out.println(service.route(new OrderToRoute("O-1", "ACC-STAFF-1", "ES", "US0378331005")));
        System.out.println(service.route(new OrderToRoute("O-2", "ACC-STAFF-1", "NL", "US0378331005")));

        // How many of 10,000 ES accounts got the new path? Expect roughly 10%.
        var byPath = IntStream.range(0, 10_000)
                .mapToObj(i -> service.route(new OrderToRoute("O-" + i, "ACC-" + i, "ES", "ES0144580Y14")))
                .collect(Collectors.groupingBy(OrderRouter.RoutingDecision::routedBy, Collectors.counting()));
        System.out.println("ES split at 10%: " + byPath);

        // Same account, same answer, every time (stable bucketing)
        var first = service.route(new OrderToRoute("A", "ACC-42", "ES", "ES0144580Y14")).routedBy();
        var again = service.route(new OrderToRoute("B", "ACC-42", "ES", "ES0144580Y14")).routedBy();
        System.out.println("ACC-42 stable: " + first.equals(again));

        // Incident: venue problem -> on-call flips the kill switch, no deploy
        flags.update(Flag.ORDER_PLACEMENT_ENABLED, RolloutRule.off());
        try {
            service.route(new OrderToRoute("O-X", "ACC-1", "ES", "ES0144580Y14"));
        } catch (RoutingService.OrderPlacementSuspendedException e) {
            System.out.println("kill switch: " + e.getMessage());
        }
    }
}
