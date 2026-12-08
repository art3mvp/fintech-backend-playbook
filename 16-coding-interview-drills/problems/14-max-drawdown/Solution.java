import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 14 - Maximum drawdown of an equity curve (largest peak-to-trough fall, relative to the peak).
 * Pattern: single pass with running maximum; compare ratios by cross-multiplication (no division, no double).
 */
public class Solution {

    record Drawdown(int peakIdx, int troughIdx, BigDecimal percent) {
        @Override
        public String toString() {
            return peakIdx < 0 ? "no drawdown (0.00%)"
                    : "peak=" + peakIdx + " trough=" + troughIdx + " maxDrawdown=" + percent + "%";
        }
    }

    /** equityCents: strictly positive account values in cents, one per day. */
    static Drawdown maxDrawdown(long[] equityCents) {
        int peak = 0;
        int bestPeak = -1, bestTrough = -1;
        long bestFall = 0, bestPeakValue = 1;
        for (int i = 1; i < equityCents.length; i++) {
            if (equityCents[i] > equityCents[peak]) {
                peak = i;               // new high: it cannot be a trough
                continue;
            }
            long fall = equityCents[peak] - equityCents[i];
            // fall/peakValue > bestFall/bestPeakValue  <=>  fall*bestPeakValue > bestFall*peakValue (both > 0)
            if (Math.multiplyExact(fall, bestPeakValue) > Math.multiplyExact(bestFall, equityCents[peak])) {
                bestFall = fall;
                bestPeakValue = equityCents[peak];
                bestPeak = peak;
                bestTrough = i;
            }
        }
        BigDecimal pct = BigDecimal.valueOf(bestFall).multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(bestPeakValue), 2, RoundingMode.HALF_EVEN);
        return new Drawdown(bestPeak, bestTrough, pct);
    }

    public static void main(String[] args) {
        long[][] samples = {
                {10000, 11000, 10500, 12000, 9000, 9500, 13000, 11700},
                {100, 200, 300},
                {5000, 4000, 4500, 3000, 6000, 4200},
                {1000, 500, 10000, 8000}
        };
        for (int i = 0; i < samples.length; i++) {
            System.out.println("Example " + (i + 1) + ": " + maxDrawdown(samples[i]));
        }
    }
}
