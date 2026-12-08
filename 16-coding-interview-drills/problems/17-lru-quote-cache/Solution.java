import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 17 - LRU cache for the latest quote per instrument.
 * Pattern: design - hash map for O(1) lookup + doubly linked list for O(1) recency updates.
 */
public class Solution {

    interface QuoteCache {
        Optional<BigDecimal> get(String instrumentId);

        void put(String instrumentId, BigDecimal price);

        List<String> keysMostRecentFirst();
    }

    /** Hand-written version: what the interviewer usually wants to see. Not thread-safe. */
    static final class ManualLruQuoteCache implements QuoteCache {
        private static final class Node {
            final String key;
            BigDecimal value;
            Node prev, next;

            Node(String key, BigDecimal value) {
                this.key = key;
                this.value = value;
            }
        }

        private final int capacity;
        private final Map<String, Node> index = new HashMap<>();
        private final Node head = new Node(null, null);   // sentinel: head.next is the most recently used
        private final Node tail = new Node(null, null);   // sentinel: tail.prev is the least recently used

        ManualLruQuoteCache(int capacity) {
            if (capacity <= 0) throw new IllegalArgumentException("capacity must be positive");
            this.capacity = capacity;
            head.next = tail;
            tail.prev = head;
        }

        @Override
        public Optional<BigDecimal> get(String instrumentId) {
            Node n = index.get(instrumentId);
            if (n == null) return Optional.empty();
            moveToFront(n);
            return Optional.of(n.value);
        }

        @Override
        public void put(String instrumentId, BigDecimal price) {
            Node n = index.get(instrumentId);
            if (n != null) {                     // update counts as a use
                n.value = price;
                moveToFront(n);
                return;
            }
            if (index.size() == capacity) {      // evict before inserting so we never exceed capacity
                Node lru = tail.prev;
                unlink(lru);
                index.remove(lru.key);
            }
            n = new Node(instrumentId, price);
            index.put(instrumentId, n);
            linkAfterHead(n);
        }

        @Override
        public List<String> keysMostRecentFirst() {
            var keys = new ArrayList<String>();
            for (Node n = head.next; n != tail; n = n.next) keys.add(n.key);
            return keys;
        }

        private void moveToFront(Node n) {
            unlink(n);
            linkAfterHead(n);
        }

        private void unlink(Node n) {
            n.prev.next = n.next;
            n.next.prev = n.prev;
        }

        private void linkAfterHead(Node n) {
            n.next = head.next;
            n.prev = head;
            head.next.prev = n;
            head.next = n;
        }
    }

    /** Library version: LinkedHashMap in access order + removeEldestEntry. Say it exists, then build the manual one. */
    static final class LinkedHashMapQuoteCache implements QuoteCache {
        private final LinkedHashMap<String, BigDecimal> map;

        LinkedHashMapQuoteCache(int capacity) {
            this.map = new LinkedHashMap<>(16, 0.75f, true) {   // true = access order, not insertion order
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, BigDecimal> eldest) {
                    return size() > capacity;
                }
            };
        }

        @Override
        public Optional<BigDecimal> get(String instrumentId) {
            return Optional.ofNullable(map.get(instrumentId));
        }

        @Override
        public void put(String instrumentId, BigDecimal price) {
            map.put(instrumentId, price);
        }

        @Override
        public List<String> keysMostRecentFirst() {
            return List.copyOf(map.sequencedKeySet().reversed());   // Java 21 SequencedCollection
        }
    }

    static String run(QuoteCache cache, List<String> commands) {
        var out = new ArrayList<String>();
        for (String cmd : commands) {
            String[] p = cmd.split(" ");
            switch (p[0]) {
                case "put" -> cache.put(p[1], new BigDecimal(p[2]));
                case "get" -> out.add("get " + p[1] + "=" + cache.get(p[1]).map(BigDecimal::toPlainString).orElse("MISS"));
                default -> throw new IllegalArgumentException("unknown command " + cmd);
            }
        }
        return String.join(" ", out) + " | MRU->LRU " + cache.keysMostRecentFirst();
    }

    public static void main(String[] args) {
        var commands = List.of("put AAPL 189.10", "put MSFT 410.00", "get AAPL", "put TSLA 250.00", "get MSFT",
                "put AAPL 190.00", "put NVDA 120.00", "get TSLA", "get AAPL", "get NVDA");
        System.out.println("manual:        " + run(new ManualLruQuoteCache(2), commands));
        System.out.println("linkedHashMap: " + run(new LinkedHashMapQuoteCache(2), commands));
    }
}
