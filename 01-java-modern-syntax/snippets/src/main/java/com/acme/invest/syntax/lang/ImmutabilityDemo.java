package com.acme.invest.syntax.lang;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Immutable collections: List.of / Set.of / Map.of, copyOf, Stream.toList(), unmodifiable views.
 */
public class ImmutabilityDemo {

    static void attempt(String label, Runnable r) {
        try {
            r.run();
            System.out.println(label + ": ok");
        } catch (RuntimeException e) {
            System.out.println(label + ": " + e.getClass().getSimpleName());
        }
    }

    public static void main(String[] args) {
        // 1. Factory methods: immutable, null-hostile, compact.
        List<String> venues = List.of("XNAS", "XNYS", "XETR");
        attempt("List.of add", () -> venues.add("XLON"));               // UnsupportedOperationException
        attempt("List.of with null", () -> List.of("XNAS", null));      // NullPointerException
        attempt("List.of contains(null)", () -> venues.contains(null)); // NPE too! (surprising)
        attempt("Set.of duplicate", () -> Set.of("BUY", "BUY"));        // IllegalArgumentException
        attempt("Map.of duplicate key", () -> Map.of("EUR", 2, "EUR", 2)); // IllegalArgumentException
        // Map.of has overloads up to 10 key/value pairs; beyond that use Map.ofEntries(Map.entry(k, v), ...).
        Map<String, Integer> minorUnits = Map.ofEntries(Map.entry("EUR", 2), Map.entry("JPY", 0));
        System.out.println(minorUnits.get("JPY"));
        // Iteration order of Set.of / Map.of is deliberately unspecified and changes between JVM runs.

        // 2. Unmodifiable VIEW vs immutable COPY.
        List<String> source = new ArrayList<>(List.of("O-1", "O-2"));
        List<String> view = Collections.unmodifiableList(source); // read-only window on a mutable list
        List<String> copy = List.copyOf(source);                  // snapshot
        source.add("O-3");
        System.out.println("view=" + view + " copy=" + copy);       // the view sees O-3, the copy doesn't

        // 3. Stream.toList() (Java 16) vs Collectors.toList() vs toUnmodifiableList()
        List<String> a = Stream.of("O-1", "O-2").toList();                         // unmodifiable, allows nulls
        List<String> b = Stream.of("O-1", "O-2").collect(Collectors.toList());     // in practice ArrayList (mutable) - NOT guaranteed by spec
        List<String> c = Stream.of("O-1", "O-2").collect(Collectors.toUnmodifiableList()); // unmodifiable, rejects nulls
        attempt("toList() add", () -> a.add("X"));
        attempt("Collectors.toList() add", () -> b.add("X"));
        attempt("toUnmodifiableList() add", () -> c.add("X"));
        attempt("toList() with null", () -> Stream.of("O-1", null).toList());
        attempt("toUnmodifiableList() with null", () -> Stream.of("O-1", null).collect(Collectors.toUnmodifiableList()));
        // Rule: use .toList() by default. If you need to mutate the result, say so explicitly:
        List<String> mutable = Stream.of("O-1").collect(Collectors.toCollection(ArrayList::new));
        mutable.add("O-2");
        System.out.println(mutable);

        // 4. Immutability is shallow: an immutable list of mutable objects is still mutable inside.
        List<StringBuilder> shallow = List.of(new StringBuilder("O-1"));
        shallow.get(0).append("-MUTATED");
        System.out.println(shallow);
    }
}

/* Expected output:
List.of add: UnsupportedOperationException
List.of with null: NullPointerException
List.of contains(null): NullPointerException
Set.of duplicate: IllegalArgumentException
Map.of duplicate key: IllegalArgumentException
0
view=[O-1, O-2, O-3] copy=[O-1, O-2]
toList() add: UnsupportedOperationException
Collectors.toList() add: ok
toUnmodifiableList() add: UnsupportedOperationException
toList() with null: ok
toUnmodifiableList() with null: NullPointerException
[O-1, O-2]
[O-1-MUTATED]
*/
