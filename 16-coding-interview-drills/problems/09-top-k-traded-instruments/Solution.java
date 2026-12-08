import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.stream.Collectors;

/**
 * 09 - Top K most traded instruments by total quantity.
 * Pattern: hash map aggregation + bounded min-heap of size K (top-K).
 */
public class Solution {

    record Trade(String instrumentId, long quantity) {}

    record Volume(String instrumentId, long total) {
        @Override
        public String toString() {
            return instrumentId + "=" + total;
        }
    }

    /** Best first: higher volume, then alphabetical instrument id to break ties deterministically. */
    static final Comparator<Volume> RANKING =
            Comparator.comparingLong(Volume::total).reversed().thenComparing(Volume::instrumentId);

    static Map<String, Long> totals(List<Trade> trades) {
        return trades.stream()
                .collect(Collectors.groupingBy(Trade::instrumentId, Collectors.summingLong(Trade::quantity)));
    }

    /** O(n + m log k): n trades, m distinct instruments. The heap never holds more than k+1 elements. */
    static List<Volume> topK(List<Trade> trades, int k) {
        // Head of the heap = the WORST of the current top-k, so it is the one we evict
        var heap = new PriorityQueue<Volume>(RANKING.reversed());
        totals(trades).forEach((id, total) -> {
            heap.offer(new Volume(id, total));
            if (heap.size() > k) heap.poll();
        });
        return heap.stream().sorted(RANKING).toList();
    }

    /** O(n + m log m): simpler; fine when m is small. Say this first in an interview, then optimise. */
    static List<Volume> topKBySorting(List<Trade> trades, int k) {
        return totals(trades).entrySet().stream()
                .map(e -> new Volume(e.getKey(), e.getValue()))
                .sorted(RANKING)
                .limit(k)
                .toList();
    }

    public static void main(String[] args) {
        var trades = List.of(
                new Trade("AAPL", 100), new Trade("MSFT", 50), new Trade("TSLA", 300), new Trade("AAPL", 250),
                new Trade("MSFT", 400), new Trade("NVDA", 120), new Trade("TSLA", 50), new Trade("NVDA", 230));
        for (int k : new int[]{2, 3, 10}) {
            System.out.println("k=" + k + ": " + topK(trades, k)
                    + " sortingAgrees=" + topK(trades, k).equals(topKBySorting(trades, k)));
        }
    }
}
