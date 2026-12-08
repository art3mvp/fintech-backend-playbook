import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayDeque;
import java.util.List;

/**
 * 13 - Rolling VWAP over a time window and simple moving average over the last N prices.
 * Pattern: sliding window with running sums (add on enter, subtract on exit).
 */
public class Solution {

    record Trade(long tsSec, BigDecimal price, long qty) {
        BigDecimal notional() {
            return price.multiply(BigDecimal.valueOf(qty));
        }
    }

    /** VWAP of trades with ts in (now - window, now]. Timestamps arrive in non-decreasing order. */
    static final class WindowVwap {
        private final long windowSec;
        private final ArrayDeque<Trade> window = new ArrayDeque<>();
        private BigDecimal notional = BigDecimal.ZERO;   // sum(price * qty) of trades in the window
        private long volume = 0;                         // sum(qty) of trades in the window

        WindowVwap(long windowSec) {
            this.windowSec = windowSec;
        }

        BigDecimal onTrade(Trade t) {
            window.addLast(t);
            notional = notional.add(t.notional());
            volume += t.qty();
            // Evict from the head; the trade just added is never evicted because window > 0
            while (window.peekFirst().tsSec() <= t.tsSec() - windowSec) {
                Trade old = window.pollFirst();
                notional = notional.subtract(old.notional());
                volume -= old.qty();
            }
            return notional.divide(BigDecimal.valueOf(volume), 4, RoundingMode.HALF_EVEN);
        }
    }

    /** Average of the last n prices (fewer at the start). */
    static final class SimpleMovingAverage {
        private final int n;
        private final ArrayDeque<BigDecimal> last = new ArrayDeque<>();
        private BigDecimal sum = BigDecimal.ZERO;

        SimpleMovingAverage(int n) {
            this.n = n;
        }

        BigDecimal next(BigDecimal price) {
            last.addLast(price);
            sum = sum.add(price);
            if (last.size() > n) sum = sum.subtract(last.pollFirst());
            return sum.divide(BigDecimal.valueOf(last.size()), 4, RoundingMode.HALF_EVEN);
        }
    }

    public static void main(String[] args) {
        var trades = List.of(
                new Trade(0, new BigDecimal("10.00"), 100),
                new Trade(10, new BigDecimal("10.50"), 300),
                new Trade(30, new BigDecimal("10.20"), 100),
                new Trade(65, new BigDecimal("10.40"), 200),
                new Trade(100, new BigDecimal("10.00"), 400));
        var vwap = new WindowVwap(60);
        System.out.println("VWAP(60s): " + trades.stream().map(vwap::onTrade).toList());
        var sma = new SimpleMovingAverage(3);
        System.out.println("SMA(3):    " + trades.stream().map(Trade::price).map(sma::next).toList());
    }
}
