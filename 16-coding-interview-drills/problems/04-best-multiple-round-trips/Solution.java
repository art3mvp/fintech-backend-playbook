import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

/**
 * 04 - Best profit with unlimited (non-overlapping) round trips.
 * Pattern: greedy - collect every positive day-to-day move; valley/peak version to report the trades.
 */
public class Solution {

    record RoundTrip(int buyDay, int sellDay) {
        @Override
        public String toString() {
            return buyDay + "->" + sellDay;
        }
    }

    /** Sum of all positive consecutive differences. Readable as a stream. */
    static long maxProfitCents(long[] p) {
        return IntStream.range(1, p.length)
                .mapToLong(i -> Math.max(0, p[i] - p[i - 1]))
                .sum();
    }

    /** Same profit, but expressed as the actual trades: buy at each local valley, sell at the next local peak. */
    static List<RoundTrip> roundTrips(long[] p) {
        var trips = new ArrayList<RoundTrip>();
        int n = p.length;
        int i = 0;
        while (i < n - 1) {
            while (i < n - 1 && p[i + 1] <= p[i]) i++;   // walk down to a valley
            int buy = i;
            while (i < n - 1 && p[i + 1] >= p[i]) i++;   // walk up to a peak
            if (i > buy) trips.add(new RoundTrip(buy, i));
        }
        return trips;
    }

    public static void main(String[] args) {
        long[][] samples = {
                {710, 150, 530, 340, 640, 410},
                {100, 200, 300, 400},
                {500, 400, 300}
        };
        for (int i = 0; i < samples.length; i++) {
            System.out.println("Example " + (i + 1) + ": profit=" + BigDecimal.valueOf(maxProfitCents(samples[i]), 2)
                    + " trips=" + roundTrips(samples[i]));
        }
    }
}
