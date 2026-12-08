import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 21 - Invest new cash into a portfolio, buy-only, in fixed lots, always topping up the most underweight holding.
 * Pattern: sorting + greedy with a max-heap keyed on "gap to target".
 */
public class Solution {

    /** valueCents: current market value; targetBp: target weight in basis points (sum = 10_000). */
    record Holding(String id, long valueCents, int targetBp) {}

    record Gap(String id, long gapCents) {}

    record Allocation(Map<String, Long> buysCents, long cashLeftCents) {}

    static Allocation allocate(List<Holding> holdings, long cashCents, long lotCents) {
        int bpSum = holdings.stream().mapToInt(Holding::targetBp).sum();
        if (bpSum != 10_000) throw new IllegalArgumentException("weights must sum to 100%, got " + bpSum + " bp");
        long finalTotal = holdings.stream().mapToLong(Holding::valueCents).sum() + cashCents;

        // Largest gap first; ties alphabetically so the result is deterministic
        var mostUnderweight = new PriorityQueue<>(
                Comparator.comparingLong(Gap::gapCents).reversed().thenComparing(Gap::id));
        holdings.forEach(h -> mostUnderweight.add(
                new Gap(h.id(), finalTotal * h.targetBp() / 10_000 - h.valueCents())));  // target - current

        Map<String, Long> buys = new TreeMap<>();
        long cash = cashCents;
        while (cash >= lotCents) {
            Gap g = mostUnderweight.poll();
            if (g.gapCents() <= 0) break;            // nobody is underweight: keep the rest as cash
            buys.merge(g.id(), lotCents, Long::sum);
            cash -= lotCents;
            mostUnderweight.add(new Gap(g.id(), g.gapCents() - lotCents));   // re-insert with the updated key
        }
        return new Allocation(buys, cash);
    }

    static String money(long cents) {
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }

    static String describe(List<Holding> holdings, long cash, Allocation a) {
        long total = holdings.stream().mapToLong(Holding::valueCents).sum() + cash;
        String buys = a.buysCents().isEmpty() ? "no trades" : a.buysCents().entrySet().stream()
                .map(e -> "BUY " + e.getKey() + " " + money(e.getValue()))
                .collect(Collectors.joining(", "));
        String weights = holdings.stream()
                .sorted(Comparator.comparing(Holding::id))
                .map(h -> {
                    long after = h.valueCents() + a.buysCents().getOrDefault(h.id(), 0L);
                    var pct = BigDecimal.valueOf(after * 100).divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_EVEN);
                    return h.id() + "=" + pct + "%";
                })
                .collect(Collectors.joining(" "));
        return buys + " | weights after: " + weights + " | cash left " + money(a.cashLeftCents());
    }

    public static void main(String[] args) {
        var holdings = List.of(
                new Holding("EQ_WORLD", 600_000, 5_000),
                new Holding("BONDS", 250_000, 3_000),
                new Holding("EM", 100_000, 2_000));
        long cash1 = 100_000, cash2 = 5_000, lot = 10_000;
        System.out.println("Example 1: " + describe(holdings, cash1, allocate(holdings, cash1, lot)));
        System.out.println("Example 2: " + describe(holdings, cash2, allocate(holdings, cash2, lot)));
    }
}
