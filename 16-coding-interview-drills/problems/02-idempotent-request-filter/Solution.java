import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 02 - Detect duplicate (idempotent replay) order requests inside a time window.
 * Pattern: hash map lookup + FIFO queue for time-based eviction (bounded memory).
 */
public class Solution {

    record Request(long timestampSec, String idempotencyKey) {}

    enum Verdict { ACCEPT, DUPLICATE }

    static final class IdempotencyFilter {
        private final long windowSec;
        private final Map<String, Long> acceptedAt = new HashMap<>();
        private final ArrayDeque<Request> acceptedLog = new ArrayDeque<>(); // accepted requests in time order

        IdempotencyFilter(long windowSec) {
            this.windowSec = windowSec;
        }

        /** Timestamps are non-decreasing. A key is a duplicate if it was ACCEPTED less than windowSec ago. */
        Verdict submit(Request r) {
            evictExpired(r.timestampSec());
            if (acceptedAt.containsKey(r.idempotencyKey())) {
                return Verdict.DUPLICATE; // a replay does not extend the window
            }
            acceptedAt.put(r.idempotencyKey(), r.timestampSec());
            acceptedLog.addLast(r);
            return Verdict.ACCEPT;
        }

        private void evictExpired(long now) {
            // Expired means: acceptedAt <= now - window. Oldest entries sit at the head of the queue.
            while (!acceptedLog.isEmpty() && acceptedLog.peekFirst().timestampSec() <= now - windowSec) {
                var old = acceptedLog.pollFirst();
                acceptedAt.remove(old.idempotencyKey(), old.timestampSec()); // only if the map still holds that entry
            }
        }

        int trackedKeys() {
            return acceptedAt.size();
        }
    }

    static String run(long windowSec, List<Request> requests) {
        var filter = new IdempotencyFilter(windowSec);
        String verdicts = requests.stream()          // stream is fine: submit() is called once per element, in order
                .map(filter::submit)
                .map(Verdict::name)
                .collect(Collectors.joining(" "));
        return verdicts + " (keys tracked: " + filter.trackedKeys() + ")";
    }

    public static void main(String[] args) {
        System.out.println("Example 1: " + run(10, List.of(
                new Request(1, "k1"), new Request(3, "k2"), new Request(5, "k1"),
                new Request(11, "k1"), new Request(12, "k2"), new Request(14, "k1"))));
        System.out.println("Example 2: " + run(5, List.of(
                new Request(0, "pay-1"), new Request(5, "pay-1"), new Request(5, "pay-1"))));
    }
}
