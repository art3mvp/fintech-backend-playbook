import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * 22 - Link accounts that share any identifier (email, IBAN, phone) into one client "household".
 * Pattern: union-find (disjoint set union) with path halving and union by size.
 */
public class Solution {

    record Account(String accountId, List<String> identifiers) {}

    static final class UnionFind {
        private final int[] parent;
        private final int[] size;

        UnionFind(int n) {
            parent = IntStream.range(0, n).toArray();   // every element starts as its own root
            size = new int[n];
            java.util.Arrays.fill(size, 1);
        }

        int find(int x) {
            while (parent[x] != x) {
                parent[x] = parent[parent[x]];   // path halving: keeps trees almost flat
                x = parent[x];
            }
            return x;
        }

        boolean union(int a, int b) {
            int ra = find(a), rb = find(b);
            if (ra == rb) return false;
            if (size[ra] < size[rb]) {          // attach the smaller tree under the larger one
                int t = ra;
                ra = rb;
                rb = t;
            }
            parent[rb] = ra;
            size[ra] += size[rb];
            return true;
        }
    }

    static List<List<String>> households(List<Account> accounts) {
        var uf = new UnionFind(accounts.size());
        Map<String, Integer> firstOwner = new HashMap<>();   // identifier -> first account index that used it
        for (int i = 0; i < accounts.size(); i++) {
            for (String id : accounts.get(i).identifiers()) {
                Integer owner = firstOwner.putIfAbsent(normalise(id), i);
                if (owner != null) uf.union(owner, i);
            }
        }
        return IntStream.range(0, accounts.size()).boxed()
                .collect(Collectors.groupingBy(uf::find,
                        Collectors.mapping(i -> accounts.get(i).accountId(), Collectors.toList())))
                .values().stream()
                .map(group -> group.stream().sorted().toList())
                .sorted(Comparator.comparing((List<String> g) -> g.getFirst()))
                .toList();
    }

    /** Real systems need per-type normalisation (E.164 phones, IBAN without spaces); this is the minimum. */
    static String normalise(String identifier) {
        return identifier.strip().replace(" ", "").toLowerCase(Locale.ROOT);
    }

    public static void main(String[] args) {
        var accounts = List.of(
                new Account("ACC1", List.of("email:ana@example.com", "iban:ES11 0001")),
                new Account("ACC2", List.of("iban:ES110001", "phone:+34600000001")),
                new Account("ACC3", List.of("email:bob@example.org")),
                new Account("ACC4", List.of("phone:+34600000001")),
                new Account("ACC5", List.of("EMAIL:Bob@Example.org", "iban:NL22")),
                new Account("ACC6", List.of("iban:DE33")));
        var groups = households(accounts);
        System.out.println("Example 1: " + "households=" + groups.size() + " " + groups);

        var chain = List.of(
                new Account("A1", List.of("x")),
                new Account("A2", List.of("y")),
                new Account("A3", List.of("x", "y")));
        var groups2 = households(chain);
        System.out.println("Example 2: " + "households=" + groups2.size() + " " + groups2);
    }
}
