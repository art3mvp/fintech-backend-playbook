import java.math.BigDecimal;

/**
 * 03 - Best single round trip (buy once, sell once later).
 * Pattern: one pass keeping the running minimum (a degenerate sliding window / Kadane-style scan).
 */
public class Solution {

    /** buyDay/sellDay are -1 when no profitable trade exists. Prices are in cents (long) to stay exact. */
    record RoundTrip(int buyDay, int sellDay, long profitCents) {
        @Override
        public String toString() {
            return "buyDay=" + buyDay + " sellDay=" + sellDay + " profit=" + BigDecimal.valueOf(profitCents, 2);
        }
    }

    static RoundTrip bestSingleRoundTrip(long[] pricesCents) {
        int minDay = 0;               // cheapest day seen so far (candidate buy day)
        int bestBuy = -1, bestSell = -1;
        long best = 0;
        for (int day = 1; day < pricesCents.length; day++) {
            long profit = pricesCents[day] - pricesCents[minDay];
            if (profit > best) {      // strict: keeps the earliest best trade
                best = profit;
                bestBuy = minDay;
                bestSell = day;
            }
            if (pricesCents[day] < pricesCents[minDay]) {
                minDay = day;         // update AFTER using it: you cannot sell on the day you buy
            }
        }
        return new RoundTrip(bestBuy, bestSell, best);
    }

    public static void main(String[] args) {
        long[][] samples = {
                {710, 150, 530, 340, 640, 410},
                {700, 600, 500},
                {500},
                {300, 300, 310, 290, 310}
        };
        for (int i = 0; i < samples.length; i++) {
            System.out.println("Example " + (i + 1) + ": " + bestSingleRoundTrip(samples[i]));
        }
    }
}
