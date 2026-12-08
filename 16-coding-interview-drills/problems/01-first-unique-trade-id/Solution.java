import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 01 - First non-repeating trade id in a stream.
 * Pattern: hash map counting + queue of candidates with lazy cleanup.
 */
public class Solution {

    /** Online structure: ids arrive one by one; at any time we can ask for the first id seen exactly once. */
    static final class FirstUniqueTracker {
        private final Map<String, Integer> counts = new HashMap<>();
        private final ArrayDeque<String> candidates = new ArrayDeque<>(); // arrival order; may contain stale ids

        void accept(String tradeId) {
            // merge returns the new count: only the first sighting becomes a candidate
            if (counts.merge(tradeId, 1, Integer::sum) == 1) {
                candidates.addLast(tradeId);
            }
        }

        Optional<String> firstUnique() {
            // Lazy cleanup: every id is polled at most once over the whole stream -> amortised O(1)
            while (!candidates.isEmpty() && counts.get(candidates.peekFirst()) > 1) {
                candidates.pollFirst();
            }
            return Optional.ofNullable(candidates.peekFirst());
        }
    }

    static List<String> firstUniqueAfterEach(List<String> tradeIds) {
        var tracker = new FirstUniqueTracker();
        var out = new ArrayList<String>(tradeIds.size());
        // A loop, not a stream: we need the state of the tracker after every single element
        for (String id : tradeIds) {
            tracker.accept(id);
            out.add(tracker.firstUnique().orElse("-"));
        }
        return out;
    }

    public static void main(String[] args) {
        List<List<String>> samples = List.of(
                List.of("T1", "T2", "T1", "T3", "T2", "T3"),
                List.of("A", "A"),
                List.of("X", "Y", "Z"));
        for (int i = 0; i < samples.size(); i++) {
            System.out.println("Example " + (i + 1) + ": " + String.join(" ", firstUniqueAfterEach(samples.get(i))));
        }
    }
}
