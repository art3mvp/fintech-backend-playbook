import java.math.BigDecimal;
import java.util.Arrays;
import java.util.stream.IntStream;

/**
 * 23 - Maximum profit with at most k non-overlapping round trips (buy then sell).
 * Pattern: dynamic programming over (day, trades used, holding?) - top-down memo first, then bottom-up O(n*k).
 */
public class Solution {

    /** Bottom-up: buy[j] = best cash while holding inside trade j; sell[j] = best cash after closing trade j. */
    static long maxProfit(long[] p, int k) {
        if (k == 0 || p.length < 2) return 0;
        if (k >= p.length / 2) {   // k is effectively unlimited: the greedy of problem 04 is optimal and O(n)
            return IntStream.range(1, p.length).mapToLong(i -> Math.max(0, p[i] - p[i - 1])).sum();
        }
        long[] buy = new long[k + 1];
        long[] sell = new long[k + 1];
        Arrays.fill(buy, Long.MIN_VALUE / 2);   // "impossible"; halved so adding a price cannot overflow
        for (long price : p) {
            for (int j = 1; j <= k; j++) {
                buy[j] = Math.max(buy[j], sell[j - 1] - price);   // open trade j today, or keep holding
                sell[j] = Math.max(sell[j], buy[j] + price);      // close trade j today, or stay flat
            }
        }
        return sell[k];
    }

    /** Top-down version: the recurrence you say out loud before optimising. O(n * k * 2) states. */
    static long maxProfitMemo(long[] p, int k) {
        Long[][][] memo = new Long[p.length][k + 1][2];
        return best(p, 0, k, 0, memo);
    }

    private static long best(long[] p, int day, int tradesLeft, int holding, Long[][][] memo) {
        if (day == p.length || (tradesLeft == 0 && holding == 0)) return 0;
        if (memo[day][tradesLeft][holding] != null) return memo[day][tradesLeft][holding];
        long skip = best(p, day + 1, tradesLeft, holding, memo);
        long act = holding == 0
                ? -p[day] + best(p, day + 1, tradesLeft, 1, memo)        // buy: opens a trade
                : p[day] + best(p, day + 1, tradesLeft - 1, 0, memo);    // sell: completes it
        return memo[day][tradesLeft][holding] = Math.max(skip, act);
    }

    public static void main(String[] args) {
        long[][] samples = {
                {710, 150, 530, 340, 640, 410},
                {300, 280, 350, 320, 400, 100, 180}
        };
        for (int i = 0; i < samples.length; i++) {
            long[] p = samples[i];
            StringBuilder line = new StringBuilder("Example " + (i + 1) + ":");
            boolean agrees = true;
            for (int k = 0; k <= 3; k++) {
                long v = maxProfit(p, k);
                agrees &= v == maxProfitMemo(p, k);
                line.append(" k=").append(k).append("->").append(BigDecimal.valueOf(v, 2));
            }
            System.out.println(line + " memoAgrees=" + agrees);
        }
    }
}
