import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.List;

/**
 * 16 - FIFO lot matching: each sell consumes the oldest open buy lots; report realised P&L.
 * Pattern: queue (ArrayDeque) simulation with partial consumption of the head.
 */
public class Solution {

    enum Side { BUY, SELL }

    record Trade(Side side, long qty, BigDecimal price) {}

    record Lot(long qty, BigDecimal price) {
        @Override
        public String toString() {
            return qty + "@" + price;
        }
    }

    static final class FifoBook {
        private final ArrayDeque<Lot> lots = new ArrayDeque<>();
        private long held = 0;                       // running total avoids summing the deque on every sell
        private BigDecimal realised = BigDecimal.ZERO;

        void buy(long qty, BigDecimal price) {
            lots.addLast(new Lot(qty, price));
            held += qty;
        }

        /** Returns the realised P&L of this sell. Rejects selling more than is held (no shorting). */
        BigDecimal sell(long qty, BigDecimal price) {
            if (qty > held) throw new IllegalArgumentException("insufficient quantity (held " + held + ")");
            BigDecimal pnl = BigDecimal.ZERO;
            long remaining = qty;
            while (remaining > 0) {
                Lot oldest = lots.pollFirst();
                long used = Math.min(remaining, oldest.qty());
                pnl = pnl.add(price.subtract(oldest.price()).multiply(BigDecimal.valueOf(used)));
                if (used < oldest.qty()) {
                    lots.addFirst(new Lot(oldest.qty() - used, oldest.price())); // put the rest back at the head
                }
                remaining -= used;
            }
            held -= qty;
            realised = realised.add(pnl);
            return pnl;
        }

        List<Lot> openLots() {
            return List.copyOf(lots);
        }
    }

    static void run(String name, List<Trade> trades) {
        System.out.println(name + ":");
        var book = new FifoBook();
        for (Trade t : trades) {
            switch (t.side()) {
                case BUY -> book.buy(t.qty(), t.price());
                case SELL -> {
                    try {
                        BigDecimal pnl = book.sell(t.qty(), t.price());
                        System.out.println("  SELL " + t.qty() + " @ " + t.price() + " realised=" + pnl);
                    } catch (IllegalArgumentException e) {
                        System.out.println("  SELL " + t.qty() + " @ " + t.price() + " REJECTED: " + e.getMessage());
                    }
                }
            }
        }
        System.out.println("  total realised=" + book.realised + " open lots=" + book.openLots());
    }

    private static Trade t(Side side, long qty, String price) {
        return new Trade(side, qty, new BigDecimal(price));
    }

    public static void main(String[] args) {
        run("Example 1", List.of(
                t(Side.BUY, 100, "10.00"), t(Side.BUY, 50, "12.00"), t(Side.SELL, 120, "15.00"),
                t(Side.BUY, 30, "11.00"), t(Side.SELL, 40, "9.00")));
        run("Example 2", List.of(t(Side.SELL, 10, "5.00")));
    }
}
