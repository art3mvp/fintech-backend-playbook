package com.acme.invest.syntax.collections;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Classic live-coding exercise: a price-time priority limit order book.
 *
 * Data structure choice (say this out loud):
 *  - TreeMap<BigDecimal, Deque<Order>> per side: O(log L) to find/insert a price level (L = #levels),
 *    O(1) to get the best level (firstEntry), and levels iterate in price order.
 *  - ArrayDeque per level: FIFO = time priority; O(1) append at tail, O(1) take from head.
 *  - Bids sorted DESC (best = highest), asks sorted ASC (best = lowest).
 * Cancel-by-id would need an extra Map<orderId, Order> index (O(1) lookup) + removal from the deque (O(k)).
 */
public class MiniMatchingEngine {

    enum Side { BUY, SELL }

    /** Mutable remaining quantity on purpose: the book owns this object. Kept package-private. */
    static final class Order {
        final String orderId;
        final Side side;
        final BigDecimal price;
        long remaining;

        Order(String orderId, Side side, String price, long qty) {
            this.orderId = orderId;
            this.side = side;
            this.price = new BigDecimal(price);
            this.remaining = qty;
        }
    }

    record Fill(String buyOrderId, String sellOrderId, BigDecimal price, long qty) {
        @Override public String toString() { return buyOrderId + "<-" + sellOrderId + " " + qty + "@" + price; }
    }

    private final NavigableMap<BigDecimal, Deque<Order>> bids = new TreeMap<>(Comparator.reverseOrder());
    private final NavigableMap<BigDecimal, Deque<Order>> asks = new TreeMap<>();

    List<Fill> submit(Order incoming) {
        List<Fill> fills = new ArrayList<>();
        var opposite = incoming.side == Side.BUY ? asks : bids;

        while (incoming.remaining > 0 && !opposite.isEmpty()) {
            var bestLevel = opposite.firstEntry();
            BigDecimal levelPrice = bestLevel.getKey();
            boolean crosses = incoming.side == Side.BUY
                    ? incoming.price.compareTo(levelPrice) >= 0   // buyer willing to pay at least the ask
                    : incoming.price.compareTo(levelPrice) <= 0;  // seller willing to accept the bid
            if (!crosses) break;

            Deque<Order> queue = bestLevel.getValue();
            while (incoming.remaining > 0 && !queue.isEmpty()) {
                Order resting = queue.peekFirst();
                long qty = Math.min(incoming.remaining, resting.remaining);
                incoming.remaining -= qty;
                resting.remaining -= qty;
                // Trade happens at the RESTING order's price (it was there first).
                fills.add(incoming.side == Side.BUY
                        ? new Fill(incoming.orderId, resting.orderId, levelPrice, qty)
                        : new Fill(resting.orderId, incoming.orderId, levelPrice, qty));
                if (resting.remaining == 0) queue.pollFirst();
            }
            if (queue.isEmpty()) opposite.pollFirstEntry(); // remove the empty level, keeps firstEntry() correct
        }

        if (incoming.remaining > 0) { // rest the remainder on its own side
            var own = incoming.side == Side.BUY ? bids : asks;
            own.computeIfAbsent(incoming.price, p -> new ArrayDeque<>()).addLast(incoming);
        }
        return fills;
    }

    /** Depth snapshot: price -> total remaining quantity, in book order. Streams + TreeMap-preserving toMap. */
    static Map<BigDecimal, Long> depth(NavigableMap<BigDecimal, Deque<Order>> side) {
        return side.entrySet().stream()
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        e -> e.getValue().stream().mapToLong(o -> o.remaining).sum(),
                        (a, b) -> a + b,                              // never happens: keys are unique
                        () -> new TreeMap<>(side.comparator())));     // keep the side's ordering
    }

    public static void main(String[] args) {
        var book = new MiniMatchingEngine();
        System.out.println(book.submit(new Order("S1", Side.SELL, "10.10", 100)));
        System.out.println(book.submit(new Order("S2", Side.SELL, "10.05", 50)));
        System.out.println(book.submit(new Order("S3", Side.SELL, "10.05", 70)));
        System.out.println(book.submit(new Order("B1", Side.BUY, "10.00", 40)));
        System.out.println("asks " + depth(book.asks) + " bids " + depth(book.bids));
        // Aggressive buy: sweeps 10.05 level (S2 then S3, time priority) then part of 10.10.
        System.out.println(book.submit(new Order("B2", Side.BUY, "10.10", 150)));
        System.out.println("asks " + depth(book.asks) + " bids " + depth(book.bids));
        // Aggressive sell hits the best bid at the bid's price.
        System.out.println(book.submit(new Order("S4", Side.SELL, "9.90", 60)));
        System.out.println("asks " + depth(book.asks) + " bids " + depth(book.bids));
    }
}

/* Expected output:
[]
[]
[]
[]
asks {10.05=120, 10.10=100} bids {10.00=40}
[B2<-S2 50@10.05, B2<-S3 70@10.05, B2<-S1 30@10.10]
asks {10.10=70} bids {10.00=40}
[B1<-S4 40@10.00]
asks {9.90=20, 10.10=70} bids {}
*/
