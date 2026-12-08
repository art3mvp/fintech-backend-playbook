import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.stream.IntStream;

/**
 * 12 - Price span: how many consecutive days (ending today) closed at or below today's price.
 * Pattern: monotonic (decreasing) stack, online.
 */
public class Solution {

    static final class PriceSpanner {
        private record Entry(long price, int span) {}

        // Prices on the stack are strictly decreasing from bottom to top
        private final ArrayDeque<Entry> stack = new ArrayDeque<>();

        int next(long priceCents) {
            int span = 1;
            while (!stack.isEmpty() && stack.peek().price() <= priceCents) {
                span += stack.pop().span();   // absorb the popped day's span: each day is pushed/popped once
            }
            stack.push(new Entry(priceCents, span));
            return span;
        }
    }

    static int[] spans(long[] prices) {
        var spanner = new PriceSpanner();
        return Arrays.stream(prices).mapToInt(spanner::next).toArray(); // sequential stream keeps order
    }

    /** O(n^2) reference, the brute force you state first. */
    static int[] spansBruteForce(long[] p) {
        return IntStream.range(0, p.length).map(i -> {
            int j = i;
            while (j >= 0 && p[j] <= p[i]) j--;
            return i - j;
        }).toArray();
    }

    public static void main(String[] args) {
        long[][] samples = {
                {1520, 1490, 1470, 1480, 1470, 1500, 1530},
                {1000, 1000, 1000},
                {500, 400, 300}
        };
        for (int i = 0; i < samples.length; i++) {
            int[] s = spans(samples[i]);
            System.out.println("Example " + (i + 1) + ": " + Arrays.toString(s)
                    + " bruteForceAgrees=" + Arrays.equals(s, spansBruteForce(samples[i])));
        }
    }
}
