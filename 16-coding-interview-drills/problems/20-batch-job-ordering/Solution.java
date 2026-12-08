import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 20 - Order end-of-day batch jobs so every job runs after its prerequisites.
 * Pattern: topological sort (Kahn's algorithm with a min-heap for a deterministic order) + DFS cycle finder.
 */
public class Solution {

    sealed interface Plan permits Ordered, Blocked {}

    record Ordered(List<String> jobs) implements Plan {}

    /** Jobs that can never run: on a cycle or downstream of one. */
    record Blocked(List<String> jobs, List<String> cycle) implements Plan {}

    /** prerequisites: job -> jobs that must finish before it. Names only seen as prerequisites are jobs too. */
    static Plan plan(Map<String, List<String>> prerequisites) {
        Map<String, Set<String>> dependents = new HashMap<>();   // edge prerequisite -> job
        Map<String, Integer> indegree = new TreeMap<>();
        prerequisites.forEach((job, deps) -> {
            indegree.putIfAbsent(job, 0);
            for (String dep : deps) {
                indegree.putIfAbsent(dep, 0);
                if (dependents.computeIfAbsent(dep, k -> new TreeSet<>()).add(job)) {  // ignore duplicate edges
                    indegree.merge(job, 1, Integer::sum);
                }
            }
        });

        var ready = new PriorityQueue<String>();   // alphabetical among the runnable jobs: stable, testable output
        indegree.forEach((job, deg) -> {
            if (deg == 0) ready.add(job);
        });
        var order = new ArrayList<String>();
        while (!ready.isEmpty()) {
            String job = ready.poll();
            order.add(job);
            for (String next : dependents.getOrDefault(job, Set.of())) {
                if (indegree.merge(next, -1, Integer::sum) == 0) ready.add(next);
            }
        }
        if (order.size() == indegree.size()) return new Ordered(order);

        List<String> blocked = indegree.entrySet().stream().filter(e -> e.getValue() > 0).map(Map.Entry::getKey).toList();
        return new Blocked(blocked, findCycle(prerequisites));
    }

    private static final int WHITE = 0, GREY = 1, BLACK = 2;

    /** DFS with three colours: reaching a GREY node means we closed a cycle on the current path. */
    static List<String> findCycle(Map<String, List<String>> prerequisites) {
        Map<String, Integer> colour = new HashMap<>();
        for (String start : new TreeSet<>(prerequisites.keySet())) {
            if (colour.getOrDefault(start, WHITE) == WHITE) {
                List<String> cycle = dfs(start, prerequisites, colour, new ArrayList<>());
                if (cycle != null) return cycle;
            }
        }
        return List.of();
    }

    private static List<String> dfs(String node, Map<String, List<String>> prereqs,
                                    Map<String, Integer> colour, List<String> path) {
        colour.put(node, GREY);
        path.add(node);
        for (String dep : prereqs.getOrDefault(node, List.of())) {
            int c = colour.getOrDefault(dep, WHITE);
            if (c == GREY) {
                var cycle = new ArrayList<>(path.subList(path.indexOf(dep), path.size()));
                cycle.add(dep);   // close the loop for readability: a -> b -> c -> a
                return cycle;
            }
            if (c == WHITE) {
                var found = dfs(dep, prereqs, colour, path);
                if (found != null) return found;
            }
        }
        path.removeLast();
        colour.put(node, BLACK);
        return null;
    }

    static String render(Plan p) {
        return switch (p) {
            case Ordered o -> "ORDER " + o.jobs();
            case Blocked b -> "BLOCKED " + b.jobs() + " cycle: " + String.join(" -> ", b.cycle());
        };
    }

    public static void main(String[] args) {
        var eod = new LinkedHashMap<String, List<String>>();
        eod.put("value-positions", List.of("load-prices", "load-fx", "load-trades"));
        eod.put("compute-pnl", List.of("value-positions"));
        eod.put("send-statements", List.of("compute-pnl"));
        eod.put("reconcile-cash", List.of("load-trades"));
        System.out.println("Example 1: " + render(plan(eod)));

        var cyclic = new LinkedHashMap<String, List<String>>();
        cyclic.put("a", List.of("b"));
        cyclic.put("b", List.of("c"));
        cyclic.put("c", List.of("a"));
        cyclic.put("d", List.of());
        cyclic.put("e", List.of("a"));
        System.out.println("Example 2: " + render(plan(cyclic)));

        System.out.println("Example 3: " + render(plan(Map.of("x", List.of("x")))));
    }
}
