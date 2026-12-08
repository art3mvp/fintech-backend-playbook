import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 10 - Merge overlapping or touching trading sessions.
 * Pattern: sort by start + single pass merge (intervals).
 */
public class Solution {

    /** Minutes since midnight, closed interval [start, end]. */
    record Session(int startMin, int endMin) {
        @Override
        public String toString() {
            return String.format("%02d:%02d-%02d:%02d", startMin / 60, startMin % 60, endMin / 60, endMin % 60);
        }
    }

    static List<Session> merge(List<Session> sessions) {
        var sorted = sessions.stream().sorted(Comparator.comparingInt(Session::startMin)).toList();
        var merged = new ArrayList<Session>();
        for (Session s : sorted) {   // loop: each step depends on the last merged element
            if (!merged.isEmpty() && s.startMin() <= merged.getLast().endMin()) {   // overlap or touch
                Session last = merged.removeLast();
                merged.add(new Session(last.startMin(), Math.max(last.endMin(), s.endMin())));  // max: s may be nested
            } else {
                merged.add(s);
            }
        }
        return merged;
    }

    public static void main(String[] args) {
        System.out.println("Example 1: " + merge(List.of(
                new Session(540, 600), new Session(590, 720), new Session(800, 840),
                new Session(720, 750), new Session(900, 960), new Session(950, 955))));
        System.out.println("Example 2: " + merge(List.of()));
        System.out.println("Example 3: " + merge(List.of(new Session(480, 1020), new Session(600, 660))));
    }
}
