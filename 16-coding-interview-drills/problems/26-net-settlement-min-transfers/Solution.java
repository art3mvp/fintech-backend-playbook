import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * 26 - Net a day of internal obligations and settle them with as few transfers as possible.
 * Pattern: hash map netting + backtracking (exact, exponential) vs greedy with two heaps (fast, not always minimal).
 */
public class Solution {

    /** debtor owes creditor amount (whole currency units for readability; cents in production). */
    record Debt(String debtor, String creditor, long amount) {}

    record Transfer(String from, String to, long amount) {
        @Override
        public String toString() {
            return from + " pays " + to + " " + amount;
        }
    }

    /** Positive = is owed money (creditor), negative = owes money. Zero balances are dropped. */
    static SortedMap<String, Long> netBalances(List<Debt> debts) {
        var net = new TreeMap<String, Long>();
        for (Debt d : debts) {
            net.merge(d.creditor(), d.amount(), Long::sum);
            net.merge(d.debtor(), -d.amount(), Long::sum);
        }
        net.values().removeIf(v -> v == 0);
        return net;
    }

    /** Largest debtor pays largest creditor. At most n-1 transfers, O(n log n), but not always minimal. */
    static List<Transfer> greedy(SortedMap<String, Long> net) {
        Comparator<Map.Entry<String, Long>> byAbsDesc =
                Comparator.comparingLong((Map.Entry<String, Long> e) -> Math.abs(e.getValue())).reversed()
                        .thenComparing(Map.Entry::getKey);
        var creditors = new PriorityQueue<>(byAbsDesc);
        var debtors = new PriorityQueue<>(byAbsDesc);
        net.forEach((name, v) -> (v > 0 ? creditors : debtors).add(Map.entry(name, v)));
        var transfers = new ArrayList<Transfer>();
        while (!creditors.isEmpty()) {
            var c = creditors.poll();
            var d = debtors.poll();
            long amount = Math.min(c.getValue(), -d.getValue());
            transfers.add(new Transfer(d.getKey(), c.getKey(), amount));
            if (c.getValue() > amount) creditors.add(Map.entry(c.getKey(), c.getValue() - amount));
            if (-d.getValue() > amount) debtors.add(Map.entry(d.getKey(), d.getValue() + amount));
        }
        return transfers;
    }

    /** Exact minimum via backtracking: settle the first non-zero balance against each opposite-sign balance. */
    static List<Transfer> optimal(SortedMap<String, Long> net) {
        String[] names = net.keySet().toArray(String[]::new);
        long[] bal = net.values().stream().mapToLong(Long::longValue).toArray();
        var best = new ArrayList<List<Transfer>>();   // holder for the best path found so far
        search(0, bal, names, new ArrayList<>(), best);
        return best.isEmpty() ? List.of() : best.getFirst();
    }

    private static void search(int i, long[] bal, String[] names, List<Transfer> path, List<List<Transfer>> best) {
        while (i < bal.length && bal[i] == 0) i++;
        if (i == bal.length) {
            if (best.isEmpty() || path.size() < best.getFirst().size()) {
                best.clear();
                best.add(List.copyOf(path));
            }
            return;
        }
        if (!best.isEmpty() && path.size() + 1 >= best.getFirst().size()) return;   // cannot beat the best: prune
        for (int j = i + 1; j < bal.length; j++) {
            if (Long.signum(bal[i]) == Long.signum(bal[j]) || bal[j] == 0) continue;  // need opposite signs
            long amt = bal[i];
            // i is owed amt -> j pays i; i owes -amt -> i pays j. Either way j's balance absorbs i's.
            path.add(amt > 0 ? new Transfer(names[j], names[i], amt) : new Transfer(names[i], names[j], -amt));
            bal[j] += amt;
            search(i + 1, bal, names, path, best);
            bal[j] -= amt;                     // backtrack
            path.removeLast();
        }
    }

    /** Applies the transfers to the net balances and checks that everyone ends at zero. */
    static boolean settlesAll(SortedMap<String, Long> net, List<Transfer> transfers) {
        var check = new TreeMap<>(net);
        for (Transfer t : transfers) {
            check.merge(t.from(), t.amount(), Long::sum);   // payer's debt shrinks
            check.merge(t.to(), -t.amount(), Long::sum);    // payee's claim shrinks
        }
        return check.values().stream().allMatch(v -> v == 0);
    }

    static void run(String name, List<Debt> debts) {
        var net = netBalances(debts);
        var g = greedy(net);
        var o = optimal(net);
        System.out.println(name + ": net=" + net);
        System.out.println("  greedy (" + g.size() + "): " + g);
        System.out.println("  optimal (" + o.size() + "): " + o);
        System.out.println("  both settle all balances: " + (settlesAll(net, g) && settlesAll(net, o)));
    }

    public static void main(String[] args) {
        run("Example 1", List.of(
                new Debt("X", "A", 2), new Debt("X", "B", 3), new Debt("X", "C", 1),
                new Debt("Y", "A", 2), new Debt("Y", "C", 2)));
        run("Example 2", List.of(new Debt("A", "B", 30), new Debt("B", "C", 20), new Debt("C", "A", 10)));
    }
}
