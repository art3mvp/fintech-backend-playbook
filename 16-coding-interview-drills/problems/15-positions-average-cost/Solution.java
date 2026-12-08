import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 15 - Aggregate fills into positions with average cost and realised P&L (average-cost method).
 * Pattern: hash/tree map keyed by a composite record + immutable value objects.
 */
public class Solution {

    enum Side { BUY, SELL }

    record Fill(String accountId, String instrumentId, Side side, long qty, BigDecimal price) {}

    record PositionKey(String accountId, String instrumentId) {}

    record Position(long qty, BigDecimal avgCost, BigDecimal realisedPnl) {
        static final Position FLAT = new Position(0, BigDecimal.ZERO.setScale(4), BigDecimal.ZERO.setScale(2));

        Position buy(long q, BigDecimal price) {
            long newQty = qty + q;
            BigDecimal totalCost = avgCost.multiply(BigDecimal.valueOf(qty)).add(price.multiply(BigDecimal.valueOf(q)));
            // scale 4 for unit cost: finer than the price tick so the rounding error stays negligible
            return new Position(newQty, totalCost.divide(BigDecimal.valueOf(newQty), 4, RoundingMode.HALF_EVEN), realisedPnl);
        }

        /** Caller guarantees q <= qty (no shorting). Average cost does not change on a sell. */
        Position sell(long q, BigDecimal price) {
            BigDecimal pnl = price.subtract(avgCost).multiply(BigDecimal.valueOf(q));
            long newQty = qty - q;
            BigDecimal newAvg = newQty == 0 ? FLAT.avgCost() : avgCost;   // flat position resets the cost
            return new Position(newQty, newAvg, realisedPnl.add(pnl).setScale(2, RoundingMode.HALF_EVEN));
        }
    }

    record Result(Map<PositionKey, Position> positions, List<String> rejected) {}

    static Result process(List<Fill> fills) {
        Map<PositionKey, Position> book = new TreeMap<>(
                Comparator.comparing(PositionKey::accountId).thenComparing(PositionKey::instrumentId));
        List<String> rejected = new ArrayList<>();
        for (Fill f : fills) {   // order matters (a sell depends on earlier buys), so a plain loop
            var key = new PositionKey(f.accountId(), f.instrumentId());
            Position pos = book.getOrDefault(key, Position.FLAT);
            switch (f.side()) {
                case BUY -> book.put(key, pos.buy(f.qty(), f.price()));
                case SELL -> {
                    if (f.qty() > pos.qty()) {
                        rejected.add(f.accountId() + " " + f.instrumentId() + " SELL " + f.qty() + " (held " + pos.qty() + ")");
                    } else {
                        book.put(key, pos.sell(f.qty(), f.price()));
                    }
                }
            }
        }
        return new Result(book, rejected);
    }

    private static Fill fill(String acc, String ins, Side side, long qty, String price) {
        return new Fill(acc, ins, side, qty, new BigDecimal(price));
    }

    public static void main(String[] args) {
        var fills = List.of(
                fill("A1", "AAPL", Side.BUY, 10, "150.00"),
                fill("A1", "AAPL", Side.BUY, 30, "160.00"),
                fill("A1", "MSFT", Side.BUY, 5, "400.00"),
                fill("A1", "AAPL", Side.SELL, 15, "170.00"),
                fill("A2", "AAPL", Side.BUY, 100, "155.00"),
                fill("A1", "MSFT", Side.SELL, 5, "390.00"),
                fill("A2", "AAPL", Side.SELL, 120, "156.00"));
        Result r = process(fills);
        System.out.println("Example 1:");
        r.rejected().forEach(line -> System.out.println("  REJECTED " + line));
        r.positions().forEach((k, p) -> System.out.println("  " + k.accountId() + " " + k.instrumentId()
                + " qty=" + p.qty() + " avg=" + p.avgCost() + " realised=" + p.realisedPnl()));
    }
}
