package com.acme.invest.syntax.lang;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Switch expressions (Java 14), text blocks (Java 15), var (Java 10),
 * handy String methods (Java 11+), Sequenced Collections (Java 21).
 */
public class ModernSyntaxDemo {

    enum OrderStatus { NEW, VALIDATED, ROUTED, PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED }
    enum Side { BUY, SELL }

    // ---------------------------------------------------------------- switch expressions
    /** Arrow labels: no fall-through, no break, multiple labels per case, and the switch yields a value. */
    static boolean canCancel(OrderStatus s) {
        return switch (s) {
            case NEW, VALIDATED, ROUTED, PARTIALLY_FILLED -> true;
            case FILLED, CANCELLED, REJECTED -> false;
            // Exhaustive over the enum -> no default needed; adding a constant breaks compilation here (good).
        };
    }

    /** "yield" returns a value from a block body inside a switch expression. */
    static int signedQty(Side side, int qty) {
        return switch (side) {
            case BUY -> qty;
            case SELL -> {
                if (qty <= 0) throw new IllegalArgumentException("qty");
                yield -qty; // NOT "return": return would exit the method from inside an expression
            }
        };
    }

    /** Legal state machine for order-service. Switch expression on a String also works. */
    static boolean isValidTransition(OrderStatus from, OrderStatus to) {
        return switch (from) {
            case NEW -> to == OrderStatus.VALIDATED || to == OrderStatus.REJECTED;
            case VALIDATED -> to == OrderStatus.ROUTED || to == OrderStatus.CANCELLED || to == OrderStatus.REJECTED;
            case ROUTED, PARTIALLY_FILLED ->
                    to == OrderStatus.PARTIALLY_FILLED || to == OrderStatus.FILLED || to == OrderStatus.CANCELLED;
            case FILLED, CANCELLED, REJECTED -> false; // terminal states
        };
    }

    // ---------------------------------------------------------------- text blocks
    static String orderPlacedJson(String orderId, String isin, BigDecimal price) {
        // Text block: opening """ must be followed by a newline. Indentation is stripped relative to the
        // least-indented line (including the closing """). formatted() == String.format on the instance.
        return """
                {
                  "type": "OrderPlaced",
                  "orderId": "%s",
                  "isin": "%s",
                  "limitPrice": "%s"
                }""".formatted(orderId, isin, price.toPlainString()); // closing """ on the last line = no trailing \n
    }

    static final String POSITIONS_SQL = """
            SELECT account_id, isin, SUM(quantity) AS qty \
            FROM trades \
            WHERE account_id = ? \
            GROUP BY account_id, isin""";  // trailing "\" joins lines: a single-line string, handy for SQL

    // ---------------------------------------------------------------- var
    static void varExamples() {
        var orders = new ArrayList<String>();           // GOOD: type is obvious from the right-hand side
        var byIsin = new HashMap<String, List<String>>(); // GOOD: saves a long generic type
        orders.add("O-1");
        byIsin.computeIfAbsent("US0378331005", k -> new ArrayList<>()).add("O-1");

        for (var e : byIsin.entrySet()) {               // GOOD: Map.Entry<String, List<String>> is noise
            System.out.println("var loop: " + e.getKey() + " -> " + e.getValue());
        }
        // BAD: "var x = service.load();" - reader can't see the type. Prefer the explicit type there.
        // BAD: "var list = new ArrayList<>();" infers ArrayList<Object>. Diamond + var = lost type.
        // NOT ALLOWED: fields, method params, return types, "var x = null;", "var f = () -> 1;", array initialiser.
        var qty = 10;     // int
        var big = 10L;    // long - the literal suffix matters with var
        System.out.println("var types: " + ((Object) qty).getClass().getSimpleName() + ", "
                + ((Object) big).getClass().getSimpleName());
    }

    // ---------------------------------------------------------------- String helpers (Java 11+)
    static void stringHelpers() {
        String raw = "  US0378331005 ";                 // ends with an EM SPACE (Unicode whitespace)
        System.out.println(raw.trim().length());             // 13: trim() only removes chars <= ' ', EM SPACE stays
        System.out.println(raw.strip().length());            // 12: strip() is Unicode-whitespace aware
        System.out.println("   ".isBlank() + " " + "".isEmpty());
        System.out.println("-".repeat(10));
        System.out.println("BUY,10\nSELL,5\n".lines().count()); // lines() -> Stream<String>
        System.out.println(String.join("|", List.of("O-1", "O-2", "O-3")));
        System.out.println("O-%03d".formatted(7));           // O-007
        System.out.println("AAPL".chars().filter(Character::isUpperCase).count());
    }

    // ---------------------------------------------------------------- Sequenced collections (Java 21)
    static void sequencedCollections() {
        List<String> fills = new ArrayList<>(List.of("F-1", "F-2", "F-3"));
        // Before 21: list.get(0) and list.get(list.size() - 1). Now uniform across List, Deque, LinkedHashSet...
        System.out.println(fills.getFirst() + " " + fills.getLast() + " " + fills.reversed());

        var seen = new LinkedHashSet<>(List.of("US0378331005", "US5949181045"));
        seen.addFirst("IE00B4L5Y983");                      // SequencedSet
        System.out.println(seen);

        var lastPriceByIsin = new LinkedHashMap<String, BigDecimal>(); // insertion-ordered
        lastPriceByIsin.put("US0378331005", new BigDecimal("187.50"));
        lastPriceByIsin.put("US5949181045", new BigDecimal("415.10"));
        System.out.println(lastPriceByIsin.firstEntry() + " " + lastPriceByIsin.lastEntry().getKey());
        // NOTE: List.of(...).reversed() works too (returns a view), but getFirst() on an empty list throws.
    }

    public static void main(String[] args) {
        System.out.println(canCancel(OrderStatus.ROUTED) + " " + canCancel(OrderStatus.FILLED));
        System.out.println(signedQty(Side.SELL, 5));
        System.out.println(isValidTransition(OrderStatus.NEW, OrderStatus.FILLED)
                + " " + isValidTransition(OrderStatus.ROUTED, OrderStatus.PARTIALLY_FILLED));
        System.out.println(orderPlacedJson("O-1", "US0378331005", new BigDecimal("187.50")));
        System.out.println(POSITIONS_SQL);
        varExamples();
        stringHelpers();
        sequencedCollections();
    }
}

/* Expected output:
true false
-5
false true
{
  "type": "OrderPlaced",
  "orderId": "O-1",
  "isin": "US0378331005",
  "limitPrice": "187.50"
}
SELECT account_id, isin, SUM(quantity) AS qty FROM trades WHERE account_id = ? GROUP BY account_id, isin
var loop: US0378331005 -> [O-1]
var types: Integer, Long
13
12
true true
----------
2
O-1|O-2|O-3
O-007
4
F-1 F-3 [F-3, F-2, F-1]
[IE00B4L5Y983, US0378331005, US5949181045]
US0378331005=187.50 US5949181045
*/
