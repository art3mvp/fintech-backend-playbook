import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.stream.Stream;

/**
 * 11 - Peak number of concurrent client streaming sessions (how many stream slots do we need?).
 * Pattern: sweep line over +1/-1 events; alternative with a min-heap of end times (meeting rooms).
 */
public class Solution {

    /** Half-open interval [login, logout): a session ending at t does not overlap one starting at t. */
    record Session(int login, int logout) {}

    record Peak(int concurrent, int at) {
        @Override
        public String toString() {
            return concurrent == 0 ? "peak=0" : "peak=" + concurrent + " at t=" + at;
        }
    }

    static Peak peakBySweep(List<Session> sessions) {
        int[][] events = sessions.stream()
                .flatMap(s -> Stream.of(new int[]{s.login(), +1}, new int[]{s.logout(), -1}))
                // same time: -1 before +1, because of the half-open interval
                .sorted(Comparator.<int[]>comparingInt(e -> e[0]).thenComparingInt(e -> e[1]))
                .toArray(int[][]::new);
        int current = 0, best = 0, at = -1;
        for (int[] e : events) {
            current += e[1];
            if (current > best) {
                best = current;
                at = e[0];
            }
        }
        return new Peak(best, at);
    }

    /** Heap version: sort by login, keep logout times of active sessions in a min-heap. */
    static int peakByHeap(List<Session> sessions) {
        var byLogin = sessions.stream().sorted(Comparator.comparingInt(Session::login)).toList();
        var activeEnds = new PriorityQueue<Integer>();
        int best = 0;
        for (Session s : byLogin) {
            while (!activeEnds.isEmpty() && activeEnds.peek() <= s.login()) activeEnds.poll(); // finished sessions
            activeEnds.offer(s.logout());
            best = Math.max(best, activeEnds.size());
        }
        return best;
    }

    public static void main(String[] args) {
        List<List<Session>> samples = List.of(
                List.of(new Session(0, 30), new Session(5, 10), new Session(15, 20), new Session(10, 25), new Session(12, 14)),
                List.of(new Session(1, 2), new Session(2, 3), new Session(3, 4)),
                List.of(new Session(0, 10), new Session(0, 10), new Session(0, 10)),
                List.of());
        for (int i = 0; i < samples.size(); i++) {
            var s = samples.get(i);
            Peak p = peakBySweep(s);
            System.out.println("Example " + (i + 1) + ": " + p + " heapAgrees=" + (p.concurrent() == peakByHeap(s)));
        }
    }
}
