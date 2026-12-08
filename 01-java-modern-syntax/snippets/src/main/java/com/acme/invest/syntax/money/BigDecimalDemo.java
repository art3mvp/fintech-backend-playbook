package com.acme.invest.syntax.money;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.TreeSet;

/**
 * BigDecimal pitfalls every fintech interviewer probes.
 * BigDecimal = unscaledValue (BigInteger) x 10^-scale. 1.50 is (150, scale 2); 1.5 is (15, scale 1).
 */
public class BigDecimalDemo {

    public static void main(String[] args) {
        // 1. Why not double: binary floating point can't represent 0.1 exactly.
        System.out.println("1 double: " + (0.1 + 0.2) + "  BigDecimal: " + new BigDecimal("0.1").add(new BigDecimal("0.2")));

        // 2. NEVER new BigDecimal(double): it captures the exact binary value of the double.
        System.out.println("2 new BigDecimal(0.1)     = " + new BigDecimal(0.1));
        System.out.println("2 BigDecimal.valueOf(0.1) = " + BigDecimal.valueOf(0.1)); // uses Double.toString -> "0.1"
        System.out.println("2 new BigDecimal(\"0.1\")   = " + new BigDecimal("0.1"));  // best: from text (JSON/DB/user input)
        // From long quantities: BigDecimal.valueOf(long) - exact. Prices from JSON: configure Jackson to read
        // decimals as BigDecimal (DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS) and keep them as strings on the wire.

        // 3. equals() compares value AND scale; compareTo() compares value only.
        BigDecimal a = new BigDecimal("2.0");
        BigDecimal b = new BigDecimal("2.00");
        System.out.println("3 equals=" + a.equals(b) + " compareTo=" + a.compareTo(b));
        // Consequence: HashSet/HashMap keys treat them as different; TreeSet/TreeMap (compareTo) as equal.
        System.out.println("3 HashSet size=" + new HashSet<>(List.of(a, b)).size()
                + " TreeSet size=" + new TreeSet<>(List.of(a, b)).size());
        // Fixes: always compare with compareTo (x.compareTo(y) == 0, x.signum() > 0),
        // or normalise the scale at the boundary (setScale to currency minor units) before using as key.
        // stripTrailingZeros() also normalises, but 100 becomes 1E+2 (use toPlainString() to print).
        System.out.println("3 stripTrailingZeros: " + new BigDecimal("100.00").stripTrailingZeros()
                + " plain: " + new BigDecimal("100.00").stripTrailingZeros().toPlainString());

        // 4. Scale of results: add/subtract -> max scale; multiply -> sum of scales; divide -> must be told.
        BigDecimal price = new BigDecimal("187.45");   // scale 2
        BigDecimal qty = new BigDecimal("3");         // scale 0
        BigDecimal fx = new BigDecimal("0.9213");     // scale 4
        BigDecimal notionalEur = price.multiply(qty).multiply(fx); // scale 6
        System.out.println("4 raw=" + notionalEur + " scale=" + notionalEur.scale()
                + " -> booked=" + notionalEur.setScale(2, RoundingMode.HALF_EVEN));

        // 5. divide() without scale/rounding throws on non-terminating results.
        try {
            new BigDecimal("100").divide(new BigDecimal("3"));
        } catch (ArithmeticException e) {
            System.out.println("5 " + e.getMessage());
        }
        System.out.println("5 " + new BigDecimal("100").divide(new BigDecimal("3"), 2, RoundingMode.HALF_EVEN));
        System.out.println("5 " + new BigDecimal("100").divide(new BigDecimal("3"), MathContext.DECIMAL64)); // 16 significant digits

        // 6. setScale without a RoundingMode throws if rounding would be needed (that's a feature: no silent loss).
        try {
            new BigDecimal("10.005").setScale(2);
        } catch (ArithmeticException e) {
            System.out.println("6 " + e.getMessage());
        }

        // 7. RoundingMode cheat sheet on x.xx5 and negatives.
        for (String v : List.of("2.345", "2.355", "-2.345")) {
            BigDecimal x = new BigDecimal(v);
            System.out.printf("7 %-6s HALF_UP=%s HALF_EVEN=%s HALF_DOWN=%s UP=%s DOWN=%s CEILING=%s FLOOR=%s%n", v,
                    x.setScale(2, RoundingMode.HALF_UP), x.setScale(2, RoundingMode.HALF_EVEN),
                    x.setScale(2, RoundingMode.HALF_DOWN), x.setScale(2, RoundingMode.UP),
                    x.setScale(2, RoundingMode.DOWN), x.setScale(2, RoundingMode.CEILING), x.setScale(2, RoundingMode.FLOOR));
        }
        // HALF_EVEN (banker's rounding) avoids upward bias over many roundings: common default for accounting.
        // HALF_UP is the "school" rule, often required by regulation/contract for customer-facing amounts.
        // Fees in the broker's favour are often rounded UP; the rule must be explicit and documented.

        // 8. Allocation without losing cents: split 100.00 EUR fee across 3 accounts.
        List<BigDecimal> parts = allocate(new BigDecimal("100.00"), 3);
        System.out.println("8 " + parts + " sum=" + parts.stream().reduce(BigDecimal.ZERO, BigDecimal::add));

        // 9. Currency minor units differ: never hardcode scale 2.
        for (String code : List.of("EUR", "JPY", "BHD")) {
            Currency c = Currency.getInstance(code);
            System.out.println("9 " + code + " minor units=" + c.getDefaultFractionDigits()
                    + " -> " + new BigDecimal("1234.5678").setScale(c.getDefaultFractionDigits(), RoundingMode.HALF_EVEN));
        }

        // 10. Immutability: methods RETURN new objects. Forgetting the assignment is a silent bug.
        BigDecimal total = BigDecimal.ZERO;
        total.add(BigDecimal.TEN);              // result discarded!
        System.out.println("10 forgot assignment: " + total);
        total = total.add(BigDecimal.TEN);
        System.out.println("10 assigned: " + total);

        // 11. Sign checks and comparisons idioms
        BigDecimal pnl = new BigDecimal("-0.00");
        System.out.println("11 signum=" + pnl.signum() + " isZero=" + (pnl.compareTo(BigDecimal.ZERO) == 0)
                + " max=" + new BigDecimal("1.5").max(new BigDecimal("1.50")) + " negate=" + new BigDecimal("5").negate());

        // 12. toString can use scientific notation; use toPlainString for APIs, CSV, logs read by humans.
        BigDecimal tiny = new BigDecimal("0.0000001");
        System.out.println("12 toString=" + tiny + " plain=" + tiny.toPlainString());

        // 13. Percent and basis points: 1 bp = 0.01% = 0.0001
        BigDecimal feeBps = new BigDecimal("15"); // 15 bps
        BigDecimal fee = new BigDecimal("25000.00").multiply(feeBps).divide(new BigDecimal("10000"), 2, RoundingMode.HALF_UP);
        System.out.println("13 fee on 25,000.00 at 15bps = " + fee);
    }

    /** Largest-remainder style: give everyone floor(amount/n), distribute leftover cents one by one. */
    static List<BigDecimal> allocate(BigDecimal amount, int n) {
        BigDecimal base = amount.divide(BigDecimal.valueOf(n), amount.scale(), RoundingMode.DOWN);
        BigDecimal remainder = amount.subtract(base.multiply(BigDecimal.valueOf(n)));
        BigDecimal unit = BigDecimal.ONE.movePointLeft(amount.scale()); // 0.01 for scale 2
        int extraUnits = remainder.divide(unit).intValueExact();
        List<BigDecimal> parts = new ArrayList<>();
        for (int i = 0; i < n; i++) parts.add(i < extraUnits ? base.add(unit) : base);
        return parts;
    }
}

/* Expected output:
1 double: 0.30000000000000004  BigDecimal: 0.3
2 new BigDecimal(0.1)     = 0.1000000000000000055511151231257827021181583404541015625
2 BigDecimal.valueOf(0.1) = 0.1
2 new BigDecimal("0.1")   = 0.1
3 equals=false compareTo=0
3 HashSet size=2 TreeSet size=1
3 stripTrailingZeros: 1E+2 plain: 100
4 raw=518.093055 scale=6 -> booked=518.09
5 Non-terminating decimal expansion; no exact representable decimal result.
5 33.33
5 33.33333333333333
6 Rounding necessary
7 2.345  HALF_UP=2.35 HALF_EVEN=2.34 HALF_DOWN=2.34 UP=2.35 DOWN=2.34 CEILING=2.35 FLOOR=2.34
7 2.355  HALF_UP=2.36 HALF_EVEN=2.36 HALF_DOWN=2.35 UP=2.36 DOWN=2.35 CEILING=2.36 FLOOR=2.35
7 -2.345 HALF_UP=-2.35 HALF_EVEN=-2.34 HALF_DOWN=-2.34 UP=-2.35 DOWN=-2.34 CEILING=-2.34 FLOOR=-2.35
8 [33.34, 33.33, 33.33] sum=100.00
9 EUR minor units=2 -> 1234.57
9 JPY minor units=0 -> 1235
9 BHD minor units=3 -> 1234.568
10 forgot assignment: 0
10 assigned: 10
11 signum=0 isZero=true max=1.5 negate=-5
12 toString=1E-7 plain=0.0000001
13 fee on 25,000.00 at 15bps = 37.50
*/
