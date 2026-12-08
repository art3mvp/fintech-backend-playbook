import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 25 - FX conversion over a graph of directed quotes: reachability (BFS), best rate (Bellman-Ford on products),
 * and arbitrage detection (a cycle whose rate product is > 1).
 */
public class Solution {

    /** 1 unit of from buys rate units of to. Directed: the reverse direction is a separate quote (spread). */
    record Quote(String from, String to, BigDecimal rate) {}

    record Conversion(BigDecimal rate, List<String> path) {}

    static final MathContext MC = MathContext.DECIMAL64;   // 16 significant digits, deterministic rounding

    static Set<String> currencies(List<Quote> quotes) {
        return quotes.stream().flatMap(q -> Stream.of(q.from(), q.to())).collect(Collectors.toSet());
    }

    static boolean reachable(List<Quote> quotes, String src, String dst) {
        Map<String, List<String>> adj = quotes.stream()
                .collect(Collectors.groupingBy(Quote::from, Collectors.mapping(Quote::to, Collectors.toList())));
        var seen = new HashSet<String>(List.of(src));
        var queue = new ArrayDeque<String>(List.of(src));
        while (!queue.isEmpty()) {
            String c = queue.poll();
            if (c.equals(dst)) return true;
            for (String n : adj.getOrDefault(c, List.of())) {
                if (seen.add(n)) queue.add(n);   // add() returns false if already seen
            }
        }
        return false;
    }

    /**
     * Max-product path. Dijkstra is NOT safe here (rates > 1 behave like negative edges in -log space),
     * so we relax all edges up to V-1 times. Valid only when there is no arbitrage cycle.
     */
    static Optional<Conversion> bestRate(List<Quote> quotes, String src, String dst) {
        if (!reachable(quotes, src, dst)) return Optional.empty();
        Map<String, BigDecimal> best = new HashMap<>(Map.of(src, BigDecimal.ONE));
        Map<String, String> parent = new HashMap<>();
        int v = currencies(quotes).size();
        for (int round = 0; round < v - 1; round++) {
            boolean changed = false;
            for (Quote q : quotes) {
                BigDecimal from = best.get(q.from());
                if (from == null) continue;                       // not reached yet
                BigDecimal candidate = from.multiply(q.rate(), MC);
                BigDecimal current = best.get(q.to());
                if (current == null || candidate.compareTo(current) > 0) {
                    best.put(q.to(), candidate);
                    parent.put(q.to(), q.from());
                    changed = true;
                }
            }
            if (!changed) break;                                  // early exit: already converged
        }
        var path = new ArrayList<String>();
        for (String c = dst; c != null && path.size() <= v; c = c.equals(src) ? null : parent.get(c)) path.add(c);
        return Optional.of(new Conversion(best.get(dst), path.reversed()));
    }

    /** Super-source trick: start every currency at 1 and run V rounds; an improvement in round V+1 means a cycle. */
    static boolean hasArbitrage(List<Quote> quotes) {
        Map<String, BigDecimal> best = new HashMap<>();
        currencies(quotes).forEach(c -> best.put(c, BigDecimal.ONE));
        int v = best.size();
        for (int round = 0; round <= v; round++) {
            boolean changed = false;
            for (Quote q : quotes) {
                BigDecimal candidate = best.get(q.from()).multiply(q.rate(), MC);
                if (candidate.compareTo(best.get(q.to())) > 0) {
                    best.put(q.to(), candidate);
                    changed = true;
                }
            }
            if (!changed) return false;
            if (round == v) return true;                          // still improving after V rounds
        }
        return true;
    }

    static String describe(List<Quote> quotes, String src, String dst) {
        return src + "->" + dst + ": " + bestRate(quotes, src, dst)
                .map(c -> c.rate().setScale(4, RoundingMode.HALF_EVEN) + " via " + String.join(">", c.path()))
                .orElse("unreachable");
    }

    private static Quote q(String from, String to, String rate) {
        return new Quote(from, to, new BigDecimal(rate));
    }

    public static void main(String[] args) {
        var quotes = List.of(
                q("EUR", "USD", "1.0800"), q("USD", "JPY", "150.00"), q("EUR", "JPY", "161.00"),
                q("USD", "EUR", "0.9200"), q("GBP", "EUR", "1.1600"), q("JPY", "USD", "0.00665"));
        System.out.println("Example 1:");
        System.out.println("  " + describe(quotes, "EUR", "JPY"));
        System.out.println("  " + describe(quotes, "GBP", "JPY"));
        System.out.println("  " + describe(quotes, "JPY", "GBP"));
        System.out.println("  arbitrage=" + hasArbitrage(quotes));

        var skewed = new ArrayList<>(quotes);
        skewed.set(3, q("USD", "EUR", "0.9300"));   // EUR->USD->EUR = 1.08 * 0.93 = 1.0044 > 1
        System.out.println("Example 2: arbitrage=" + hasArbitrage(skewed));
    }
}
