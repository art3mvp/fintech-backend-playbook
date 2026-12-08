import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 06 - Group raw venue symbols by their canonical ticker.
 * Pattern: hash map grouping by a canonical key (the same idea as "group anagrams": key = normalise(value)).
 */
public class Solution {

    /** Venue suffixes we strip after a dot. In production this comes from reference data, not a constant. */
    private static final Set<String> VENUE_SUFFIXES = Set.of("O", "OQ", "N", "L", "DE", "AS");

    static String normalise(String raw) {
        // Locale.ROOT: in a Turkish locale "i".toUpperCase() is a dotted capital I and breaks matching
        String s = raw.strip().toUpperCase(Locale.ROOT);
        int space = s.indexOf(' ');
        if (space >= 0) {
            s = s.substring(0, space);                      // "AAPL US" -> "AAPL"
        }
        int dot = s.lastIndexOf('.');
        if (dot > 0 && VENUE_SUFFIXES.contains(s.substring(dot + 1))) {
            s = s.substring(0, dot);                        // "VOD.L" -> "VOD"
        }
        return s.replace('/', '.').replace('-', '.');       // share class: "BRK/B", "BRK-B" -> "BRK.B"
    }

    static Map<String, List<String>> group(List<String> rawSymbols) {
        // TreeMap for a deterministic, sorted output; toList() keeps input order inside each group
        return rawSymbols.stream()
                .collect(Collectors.groupingBy(Solution::normalise, TreeMap::new, Collectors.toList()));
    }

    public static void main(String[] args) {
        var raw = List.of("aapl.oq", "AAPL US", " aapl ", "BRK/B", "brk-b us", "BRK.B", "VOD.L", "vod ln", "MSFT");
        System.out.println("Example 1:");
        group(raw).forEach((key, members) -> System.out.println("  " + key + " -> " + members.stream()
                .map(m -> "\"" + m + "\"")
                .collect(Collectors.joining(", ", "[", "]"))));
    }
}
