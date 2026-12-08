package com.acme.invest.syntax.io;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Small language traps that cost points in timed coding rounds.
 */
public class InterviewTrapsDemo {

    public static void main(String[] args) {
        // ---------------------------------------------------------------- 1. Integer overflow
        int qty = 50_000;
        int priceCents = 50_000;
        int wrong = qty * priceCents;                 // 2.5e9 > Integer.MAX_VALUE (~2.147e9): wraps silently
        long stillWrong = qty * priceCents;           // multiplication done in int, THEN widened
        long right = (long) qty * priceCents;         // widen one operand BEFORE multiplying
        System.out.println("1 " + wrong + " " + stillWrong + " " + right);
        try {
            Math.multiplyExact(qty, priceCents);      // throws instead of wrapping: use for money-in-cents math
        } catch (ArithmeticException e) {
            System.out.println("1 multiplyExact: " + e.getMessage());
        }
        // Classic: mid = (lo + hi) / 2 overflows for big indices. Use lo + (hi - lo) / 2 or (lo + hi) >>> 1.
        int lo = 2_000_000_000, hi = 2_100_000_000;
        System.out.println("1 mid bad=" + (lo + hi) / 2 + " good=" + (lo + (hi - lo) / 2));
        System.out.println("1 Math.abs(MIN_VALUE)=" + Math.abs(Integer.MIN_VALUE)); // still negative!

        // ---------------------------------------------------------------- 2. == on Integer / Long
        Integer a = 127, b = 127, c = 128, d = 128;
        System.out.println("2 127==127 " + (a == b) + ", 128==128 " + (c == d) + ", equals " + c.equals(d));
        // Autoboxing caches -128..127, so == "works" in small tests and fails in production.
        Map<String, Long> filled = new HashMap<>(Map.of("O1", 1000L));
        Map<String, Long> ordered = new HashMap<>(Map.of("O1", 1000L));
        System.out.println("2 map values == " + (filled.get("O1") == ordered.get("O1"))
                + ", equals " + filled.get("O1").equals(ordered.get("O1")));
        // Also: Long.equals(Integer) is false even for same number: Long.valueOf(5).equals(5) -> false
        System.out.println("2 Long.equals(int) " + Long.valueOf(5).equals(5));
        // Unboxing null -> NPE: long x = map.get("missing");
        try {
            long missing = filled.get("O2");
            System.out.println(missing);
        } catch (NullPointerException e) {
            System.out.println("2 unboxing null -> NPE");
        }

        // ---------------------------------------------------------------- 3. == on String
        String s1 = "BUY";
        String s2 = new String("BUY");
        String s3 = "BU" + "Y";                       // compile-time constant -> same interned literal
        String part = "BU";
        String s4 = part + "Y";                       // runtime concat -> new object
        System.out.println("3 " + (s1 == s2) + " " + (s1 == s3) + " " + (s1 == s4) + " " + s1.equals(s4));
        // Null-safe comparisons: "BUY".equals(side) or Objects.equals(a, b). Enums: == is correct and null-safe.

        // ---------------------------------------------------------------- 4. Integer division and modulo
        System.out.println("4 7/2=" + 7 / 2 + " 7/2.0=" + 7 / 2.0 + " -7/2=" + -7 / 2 + " -7%3=" + -7 % 3
                + " floorMod(-7,3)=" + Math.floorMod(-7, 3) + " floorDiv(-7,2)=" + Math.floorDiv(-7, 2));
        // Average of ints: (double) sum / n, not sum / n.

        // ---------------------------------------------------------------- 5. char arithmetic
        char ch = '7';
        System.out.println("5 '7'-'0'=" + (ch - '0') + " '7'+1=" + (ch + 1) + " (char)('A'+2)=" + (char) ('A' + 2)
                + " Character.getNumericValue=" + Character.getNumericValue(ch));
        // Frequency counting over letters: int[26] with c - 'a' is faster than a HashMap.

        // ---------------------------------------------------------------- 6. Parsing traps
        try {
            Integer.parseInt(" 42");                   // leading space -> NumberFormatException
        } catch (NumberFormatException e) {
            System.out.println("6 parseInt(\" 42\") -> NumberFormatException; trim first: " + Integer.parseInt(" 42".trim()));
        }
        System.out.println("6 split: " + Arrays.toString("a,,b,".split(",")) + " vs " + Arrays.toString("a,,b,".split(",", -1)));
        System.out.println("6 split on '.': " + "187.50".split("\\.").length + " (regex! \".\" alone gives " + "187.50".split(".").length + ")");
        System.out.println("6 split on spaces: " + Arrays.toString("  ACC-1   AAPL ".strip().split("\\s+")));
        System.out.println("6 Long.parseLong(\"3000000000\")=" + Long.parseLong("3000000000"));

        // ---------------------------------------------------------------- 7. Arrays
        int[] lots = {3, 1, 2};
        System.out.println("7 toString(array)=" + Arrays.toString(lots) + " (println(array) prints a hash like [I@...)");
        int[] other = {3, 1, 2};
        System.out.println("7 equals " + lots.equals(other) + " Arrays.equals " + Arrays.equals(lots, other));
        Integer[] boxed = {3, 1, 2};
        Arrays.sort(boxed, Collections.reverseOrder()); // comparator sorts need Integer[], not int[]
        System.out.println("7 desc " + Arrays.toString(boxed));
        int[][] grid = new int[2][3];
        System.out.println("7 deepToString " + Arrays.deepToString(grid));
        // Arrays.asList(int[]) gives List<int[]> of size 1. Use Arrays.stream(arr).boxed().toList().
        System.out.println("7 Arrays.asList(int[]).size()=" + Arrays.asList(lots).size());
        // Arrays.asList(T...) is fixed-size: add() -> UnsupportedOperationException; set() works.

        // ---------------------------------------------------------------- 8. Collections
        List<Integer> ids = new ArrayList<>(List.of(10, 20, 30));
        ids.remove(Integer.valueOf(10));            // remove(Object)
        ids.remove(0);                              // remove(int index) -> removes 20, not "0"
        System.out.println("8 remove overloads -> " + ids);
        // Sort with a comparator that subtracts can overflow: (x, y) -> x - y. Use Integer::compare.

        // ---------------------------------------------------------------- 9. Strings in loops
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3; i++) sb.append("O-").append(i).append(i < 2 ? "," : "");
        System.out.println("9 " + sb + " reversed=" + new StringBuilder("ABC").reverse());

        // ---------------------------------------------------------------- 10. Ternary unboxing NPE
        Integer maybe = null;
        try {
            int v = true ? maybe : 0;               // mixed Integer/int ternary -> unboxing -> NPE
            System.out.println(v);
        } catch (NullPointerException e) {
            System.out.println("10 ternary unboxing -> NPE");
        }

        // ---------------------------------------------------------------- 11. Limits worth remembering
        System.out.println("11 int max=" + Integer.MAX_VALUE + " long max=" + Long.MAX_VALUE);
    }
}

/* Expected output:
1 -1794967296 -1794967296 2500000000
1 multiplyExact: integer overflow
1 mid bad=-97483648 good=2050000000
1 Math.abs(MIN_VALUE)=-2147483648
2 127==127 true, 128==128 false, equals true
2 map values == false, equals true
2 Long.equals(int) false
2 unboxing null -> NPE
3 false true false true
4 7/2=3 7/2.0=3.5 -7/2=-3 -7%3=-1 floorMod(-7,3)=2 floorDiv(-7,2)=-4
5 '7'-'0'=7 '7'+1=56 (char)('A'+2)=C Character.getNumericValue=7
6 parseInt(" 42") -> NumberFormatException; trim first: 42
6 split: [a, , b] vs [a, , b, ]
6 split on '.': 2 (regex! "." alone gives 0)
6 split on spaces: [ACC-1, AAPL]
6 Long.parseLong("3000000000")=3000000000
7 toString(array)=[3, 1, 2] (println(array) prints a hash like [I@...)
7 equals false Arrays.equals true
7 desc [3, 2, 1]
7 deepToString [[0, 0, 0], [0, 0, 0]]
7 Arrays.asList(int[]).size()=1
8 remove overloads -> [30]
9 O-0,O-1,O-2 reversed=CBA
10 ternary unboxing -> NPE
11 int max=2147483647 long max=9223372036854775807
*/
