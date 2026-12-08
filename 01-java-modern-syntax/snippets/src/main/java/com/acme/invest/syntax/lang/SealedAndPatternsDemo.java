package com.acme.invest.syntax.lang;

import java.math.BigDecimal;
import java.util.List;

/**
 * Sealed interfaces + records + pattern matching for switch (final in Java 21, JEP 441)
 * + record patterns (final in Java 21, JEP 440) + enhanced instanceof (Java 16).
 *
 * Domain: events published by order-service / execution-service on orders.v1 / executions.v1.
 */
public class SealedAndPatternsDemo {

    enum Side { BUY, SELL }

    record Instrument(String isin, String currency) {}

    // "sealed ... permits" = closed hierarchy: the compiler knows ALL subtypes,
    // so a switch over OrderEvent can be checked for exhaustiveness without a default branch.
    sealed interface OrderEvent permits OrderPlaced, OrderFilled, OrderCancelled, OrderRejected {
        String orderId(); // every record below provides this accessor automatically
    }
    record OrderPlaced(String orderId, Instrument instrument, Side side, long qty, BigDecimal limitPrice) implements OrderEvent {}
    record OrderFilled(String orderId, long filledQty, long remainingQty, BigDecimal price) implements OrderEvent {}
    record OrderCancelled(String orderId, String reason) implements OrderEvent {}
    record OrderRejected(String orderId, RejectReason reason) implements OrderEvent {}

    // Sealed hierarchies nest: reasons are themselves a closed set.
    sealed interface RejectReason permits InsufficientFunds, MarketClosed, RiskLimit {}
    record InsufficientFunds(BigDecimal required, BigDecimal available) implements RejectReason {}
    record MarketClosed(String venue) implements RejectReason {}
    record RiskLimit(String rule) implements RejectReason {}

    /** Pattern matching for switch with record deconstruction and guards. No default needed. */
    static String describe(OrderEvent event) {
        return switch (event) {
            // Record pattern: deconstructs the record into its components in one step.
            // Nested record pattern: Instrument(var isin, var ccy) pulls fields out of the inner record.
            case OrderPlaced(var id, Instrument(var isin, var ccy), var side, var qty, var px) when px == null ->
                    "%s: %s MARKET %d %s (%s)".formatted(id, side, qty, isin, ccy);
            case OrderPlaced(var id, Instrument(var isin, var ccy), var side, var qty, var px) ->
                    "%s: %s LIMIT %d %s @ %s %s".formatted(id, side, qty, isin, px, ccy);
            // Guard with "when": more specific case must come BEFORE the general one (dominance check).
            case OrderFilled(var id, var filled, var remaining, var px) when remaining == 0 ->
                    id + ": fully filled " + filled + " @ " + px;
            case OrderFilled f -> f.orderId() + ": partial fill " + f.filledQty() + ", " + f.remainingQty() + " left";
            case OrderCancelled c -> c.orderId() + ": cancelled (" + c.reason() + ")";
            // Nested switch on a nested sealed type.
            case OrderRejected(var id, var reason) -> id + ": rejected, " + switch (reason) {
                case InsufficientFunds(var req, var avail) -> "needs " + req + " but has " + avail;
                case MarketClosed(var venue) -> venue + " is closed";
                case RiskLimit(var rule) -> "risk rule " + rule;
            };
            // No default: if someone adds a new permitted subtype, this stops compiling. That's the point.
        };
    }

    /** Map an event to the next order status. Exhaustive switch returns a value (switch expression). */
    static String nextStatus(OrderEvent e) {
        return switch (e) {
            case OrderPlaced p -> "VALIDATED";
            case OrderFilled f when f.remainingQty() > 0 -> "PARTIALLY_FILLED";
            case OrderFilled f -> "FILLED";
            case OrderCancelled c -> "CANCELLED";
            case OrderRejected r -> "REJECTED";
        };
    }

    /** switch handles null explicitly since Java 21; without "case null" a null selector throws NPE. */
    static String safeDescribe(OrderEvent e) {
        return switch (e) {
            case null -> "no event";
            default -> describe(e);
        };
    }

    /** Enhanced instanceof: test + cast + bind in one expression; binding is in scope where the test is true. */
    static BigDecimal reservedCash(Object payload) {
        if (payload instanceof OrderPlaced p && p.side() == Side.BUY && p.limitPrice() != null) {
            return p.limitPrice().multiply(BigDecimal.valueOf(p.qty()));
        }
        // Record pattern in instanceof (Java 21) also works:
        if (payload instanceof OrderFilled(var id, var qty, var rem, var px) && rem == 0) {
            return BigDecimal.ZERO; // nothing left to reserve
        }
        return BigDecimal.ZERO;
    }

    /** Pattern switch over Object with type patterns: replaces long if/else instanceof chains. */
    static String classify(Object o) {
        return switch (o) {
            case Integer i when i > 1_000 -> "large int qty " + i;
            case Integer i -> "int qty " + i;
            case Long l -> "long qty " + l;
            case BigDecimal bd -> "price " + bd.toPlainString();
            case String s when s.isBlank() -> "blank string";
            case String s -> "string " + s;
            case null -> "null";
            default -> "unknown " + o.getClass().getSimpleName();
        };
    }

    public static void main(String[] args) {
        var aapl = new Instrument("US0378331005", "USD");
        List<OrderEvent> events = List.of(
                new OrderPlaced("O-1", aapl, Side.BUY, 10, new BigDecimal("187.50")),
                new OrderPlaced("O-2", aapl, Side.SELL, 5, null),
                new OrderFilled("O-1", 4, 6, new BigDecimal("187.45")),
                new OrderFilled("O-1", 6, 0, new BigDecimal("187.50")),
                new OrderCancelled("O-3", "user request"),
                new OrderRejected("O-4", new InsufficientFunds(new BigDecimal("1000.00"), new BigDecimal("250.00"))),
                new OrderRejected("O-5", new MarketClosed("XNAS")));

        events.forEach(e -> System.out.println(describe(e) + " -> " + nextStatus(e)));
        System.out.println(safeDescribe(null));
        System.out.println(reservedCash(events.get(0)));
        System.out.println(classify(5_000) + " | " + classify(7L) + " | " + classify(new BigDecimal("1E+2"))
                + " | " + classify(" ") + " | " + classify(null) + " | " + classify(List.of()));
    }
}

/* Expected output:
O-1: BUY LIMIT 10 US0378331005 @ 187.50 USD -> VALIDATED
O-2: SELL MARKET 5 US0378331005 (USD) -> VALIDATED
O-1: partial fill 4, 6 left -> PARTIALLY_FILLED
O-1: fully filled 6 @ 187.50 -> FILLED
O-3: cancelled (user request) -> CANCELLED
O-4: rejected, needs 1000.00 but has 250.00 -> REJECTED
O-5: rejected, XNAS is closed -> REJECTED
no event
1875.00
large int qty 5000 | long qty 7 | price 100 | blank string | null | unknown ListN
*/
