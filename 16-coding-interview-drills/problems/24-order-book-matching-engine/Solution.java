import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.stream.Collectors;

/**
 * 24 - Single-instrument limit order book with price-time priority, partial fills, market orders and cancels.
 * Pattern: two heaps (max-heap of bids, min-heap of asks) + hash map for O(1) cancel with lazy deletion.
 */
public class Solution {

    enum Side { BUY, SELL }

    enum Type { LIMIT, MARKET }

    /**
     * Mutable on purpose: remaining quantity changes on every partial fill and the object sits inside a heap.
     * Mutating fields that the heap comparator uses (price, seq) would corrupt the heap; we never do.
     */
    static final class Order {
        final String id;
        final Side side;
        final Type type;
        final long priceCents;   // ignored for MARKET
        final long seq;          // arrival sequence = time priority
        long remaining;
        boolean cancelled;

        Order(String id, Side side, Type type, long priceCents, long seq, long qty) {
            this.id = id;
            this.side = side;
            this.type = type;
            this.priceCents = priceCents;
            this.seq = seq;
            this.remaining = qty;
        }

        @Override
        public String toString() {
            return id + " " + remaining + "@" + BigDecimal.valueOf(priceCents, 2);
        }
    }

    record Trade(String buyId, String sellId, long qty, long priceCents) {
        @Override
        public String toString() {
            return "TRADE " + buyId + "/" + sellId + " " + qty + " @ " + BigDecimal.valueOf(priceCents, 2);
        }
    }

    record ExecutionReport(List<Trade> trades, long restingQty, long cancelledQty) {
        @Override
        public String toString() {
            var parts = new ArrayList<String>();
            trades.forEach(t -> parts.add(t.toString()));
            if (restingQty > 0) parts.add("rests " + restingQty);
            if (cancelledQty > 0) parts.add("cancelled " + cancelledQty);
            return String.join(", ", parts);
        }
    }

    static final class OrderBook {
        // Best bid = highest price, then earliest arrival. Best ask = lowest price, then earliest arrival.
        private final PriorityQueue<Order> bids = new PriorityQueue<>(
                Comparator.comparingLong((Order o) -> o.priceCents).reversed().thenComparingLong(o -> o.seq));
        private final PriorityQueue<Order> asks = new PriorityQueue<>(
                Comparator.comparingLong((Order o) -> o.priceCents).thenComparingLong(o -> o.seq));
        private final Map<String, Order> live = new HashMap<>();   // resting orders by id, for cancel
        private long nextSeq = 0;

        ExecutionReport limit(String id, Side side, long qty, long priceCents) {
            return submit(new Order(id, side, Type.LIMIT, priceCents, nextSeq++, qty));
        }

        ExecutionReport market(String id, Side side, long qty) {
            return submit(new Order(id, side, Type.MARKET, 0, nextSeq++, qty));
        }

        /** O(1): the order stays in the heap and is skipped when it reaches the top (lazy deletion). */
        boolean cancel(String id) {
            Order o = live.remove(id);
            if (o == null) return false;   // unknown, already filled or already cancelled
            o.cancelled = true;
            return true;
        }

        private ExecutionReport submit(Order in) {
            if (in.remaining <= 0) throw new IllegalArgumentException("quantity must be positive");
            if (live.containsKey(in.id)) throw new IllegalArgumentException("duplicate order id " + in.id);
            var trades = new ArrayList<Trade>();
            PriorityQueue<Order> opposite = in.side == Side.BUY ? asks : bids;
            while (in.remaining > 0) {
                Order best = peekLive(opposite);
                if (best == null || !crosses(in, best)) break;
                long qty = Math.min(in.remaining, best.remaining);
                // The resting order sets the price: the aggressor gets price improvement if it was more aggressive
                trades.add(in.side == Side.BUY
                        ? new Trade(in.id, best.id, qty, best.priceCents)
                        : new Trade(best.id, in.id, qty, best.priceCents));
                in.remaining -= qty;
                best.remaining -= qty;
                if (best.remaining == 0) {
                    opposite.poll();
                    live.remove(best.id);
                }
            }
            if (in.remaining == 0) return new ExecutionReport(trades, 0, 0);
            if (in.type == Type.MARKET) {
                return new ExecutionReport(trades, 0, in.remaining);   // no liquidity left: never rest a market order
            }
            (in.side == Side.BUY ? bids : asks).add(in);
            live.put(in.id, in);
            return new ExecutionReport(trades, in.remaining, 0);
        }

        private static boolean crosses(Order in, Order best) {
            if (in.type == Type.MARKET) return true;
            return in.side == Side.BUY ? in.priceCents >= best.priceCents : in.priceCents <= best.priceCents;
        }

        private static Order peekLive(PriorityQueue<Order> side) {
            while (!side.isEmpty() && side.peek().cancelled) side.poll();   // drop cancelled orders lazily
            return side.peek();
        }

        String snapshot() {
            return "bids=" + levels(bids) + " asks=" + levels(asks);
        }

        private static String levels(PriorityQueue<Order> side) {
            return side.stream().filter(o -> !o.cancelled).sorted(side.comparator())
                    .map(Order::toString).collect(Collectors.joining(", ", "[", "]"));
        }
    }

    public static void main(String[] args) {
        var book = new OrderBook();
        System.out.println("S1 SELL LIMIT 100 @ 10.10 -> " + book.limit("S1", Side.SELL, 100, 1010));
        System.out.println("S2 SELL LIMIT 50 @ 10.05 -> " + book.limit("S2", Side.SELL, 50, 1005));
        System.out.println("S3 SELL LIMIT 70 @ 10.10 -> " + book.limit("S3", Side.SELL, 70, 1010));
        System.out.println("B1 BUY LIMIT 40 @ 10.00 -> " + book.limit("B1", Side.BUY, 40, 1000));
        System.out.println("B2 BUY LIMIT 120 @ 10.10 -> " + book.limit("B2", Side.BUY, 120, 1010));
        System.out.println("CANCEL S3 -> " + book.cancel("S3"));
        System.out.println("CANCEL S9 -> " + book.cancel("S9"));
        System.out.println("B3 BUY MARKET 50 -> " + book.market("B3", Side.BUY, 50));
        System.out.println("S4 SELL LIMIT 60 @ 9.95 -> " + book.limit("S4", Side.SELL, 60, 995));
        System.out.println("BOOK " + book.snapshot());
    }
}
