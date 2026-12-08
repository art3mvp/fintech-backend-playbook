import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 08 - Validate order lifecycle transitions.
 * Pattern: state machine as an enum with an explicit transition table; sealed result + pattern matching.
 */
public class Solution {

    enum Status {
        NEW, VALIDATED, ROUTED, PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED;

        /** The whole lifecycle in one switch: easy to review, and the compiler forces every state to be handled. */
        Set<Status> allowedNext() {
            return switch (this) {
                case NEW -> EnumSet.of(VALIDATED, REJECTED, CANCELLED);
                case VALIDATED -> EnumSet.of(ROUTED, REJECTED, CANCELLED);
                case ROUTED -> EnumSet.of(PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED);
                case PARTIALLY_FILLED -> EnumSet.of(PARTIALLY_FILLED, FILLED, CANCELLED);
                case FILLED, CANCELLED, REJECTED -> EnumSet.noneOf(Status.class); // terminal
            };
        }
    }

    record Event(String orderId, Status target) {}

    sealed interface Outcome permits Applied, Invalid {}

    record Applied(Event event) implements Outcome {}

    record Invalid(Event event, String reason) implements Outcome {}

    static final class OrderLifecycle {
        private final Map<String, Status> current = new HashMap<>();

        Outcome apply(Event e) {
            Status from = current.get(e.orderId());
            if (from == null) {
                if (e.target() != Status.NEW) return new Invalid(e, "unknown order");
                current.put(e.orderId(), Status.NEW);
                return new Applied(e);
            }
            if (e.target() == Status.NEW) return new Invalid(e, "duplicate NEW");
            if (!from.allowedNext().contains(e.target())) return new Invalid(e, from + " -> " + e.target());
            current.put(e.orderId(), e.target());
            return new Applied(e);
        }

        Map<String, Status> snapshot() {
            return new TreeMap<>(current);
        }
    }

    static String render(Outcome o) {
        return switch (o) {   // exhaustive over the sealed interface: no default branch needed
            case Applied a -> a.event().orderId() + " " + a.event().target() + " OK";
            case Invalid i -> i.event().orderId() + " " + i.event().target() + " INVALID (" + i.reason() + ")";
        };
    }

    public static void main(String[] args) {
        var events = List.of(
                new Event("O1", Status.NEW), new Event("O1", Status.VALIDATED), new Event("O2", Status.NEW),
                new Event("O1", Status.ROUTED), new Event("O2", Status.FILLED), new Event("O1", Status.PARTIALLY_FILLED),
                new Event("O1", Status.FILLED), new Event("O1", Status.CANCELLED), new Event("O3", Status.VALIDATED),
                new Event("O2", Status.REJECTED), new Event("O2", Status.NEW));
        var lifecycle = new OrderLifecycle();
        System.out.println("Example 1:");
        events.stream().map(lifecycle::apply).map(Solution::render).forEach(line -> System.out.println("  " + line));
        System.out.println("  final=" + lifecycle.snapshot());
    }
}
