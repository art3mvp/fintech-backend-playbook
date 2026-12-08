import java.math.BigDecimal;
import java.util.List;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

/**
 * 07 - Price in force at a timestamp (last tick at or before t).
 * Pattern: binary search for the floor (last index with key <= t).
 */
public class Solution {

    record Tick(long epochSec, long priceCents) {}

    /** ticks sorted by strictly increasing epochSec. Returns empty when t is before the first tick. */
    static OptionalLong priceAt(List<Tick> ticks, long t) {
        int lo = 0, hi = ticks.size() - 1, ans = -1;
        while (lo <= hi) {
            int mid = lo + (hi - lo) / 2;            // avoids int overflow of (lo + hi)
            if (ticks.get(mid).epochSec() <= t) {
                ans = mid;                           // candidate; look right for a later one
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return ans < 0 ? OptionalLong.empty() : OptionalLong.of(ticks.get(ans).priceCents());
    }

    /** Library alternative: TreeMap.floorEntry, O(log n) per query after O(n log n) build. */
    static OptionalLong priceAtWithTreeMap(TreeMap<Long, Long> byTime, long t) {
        var e = byTime.floorEntry(t);
        return e == null ? OptionalLong.empty() : OptionalLong.of(e.getValue());
    }

    private static String fmt(OptionalLong cents) {
        return cents.isPresent() ? BigDecimal.valueOf(cents.getAsLong(), 2).toPlainString() : "NO_PRICE";
    }

    public static void main(String[] args) {
        var ticks = List.of(new Tick(100, 1010), new Tick(105, 1012), new Tick(110, 1008), new Tick(130, 1015));
        long[] queries = {99, 100, 107, 130, 500};

        String answers = LongStream.of(queries)
                .mapToObj(t -> "t=" + t + ":" + fmt(priceAt(ticks, t)))
                .collect(Collectors.joining(" "));
        System.out.println("Example 1: " + answers);

        var byTime = new TreeMap<Long, Long>();
        ticks.forEach(t -> byTime.put(t.epochSec(), t.priceCents()));
        boolean agrees = LongStream.of(queries).allMatch(t -> priceAt(ticks, t).equals(priceAtWithTreeMap(byTime, t)));
        System.out.println("TreeMap agrees: " + agrees);
    }
}
