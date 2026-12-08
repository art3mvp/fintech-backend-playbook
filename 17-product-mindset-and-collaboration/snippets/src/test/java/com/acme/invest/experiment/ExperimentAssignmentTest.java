package com.acme.invest.experiment;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExperimentAssignmentTest {

    private static final Experiment FIFTY_FIFTY = new Experiment("funding-prompt-v1", List.of(
            new Experiment.Variant("control", 50), new Experiment.Variant("prompt", 50)));

    @Test
    void sameAccountAlwaysGetsSameVariant() {
        String first = ExperimentAssignment.assign(FIFTY_FIFTY, "acc-42");
        IntStream.range(0, 100).forEach(i ->
                assertEquals(first, ExperimentAssignment.assign(FIFTY_FIFTY, "acc-42")));
    }

    @Test
    void splitIsCloseToPlannedWeights() {
        Map<String, Long> counts = IntStream.range(0, 100_000)
                .mapToObj(i -> ExperimentAssignment.assign(FIFTY_FIFTY, "acc-" + i))
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
        // With 100k accounts a fair 50/50 split stays well within +/-1 percentage point.
        assertTrue(Math.abs(counts.get("control") - 50_000) < 1_000, counts.toString());
    }

    @Test
    void weightsMustSumTo100() {
        assertThrows(IllegalArgumentException.class, () -> new Experiment("bad", List.of(
                new Experiment.Variant("a", 60), new Experiment.Variant("b", 30))));
    }

    @Test
    void bucketsAreInRange() {
        IntStream.range(0, 10_000).forEach(i -> {
            int b = ExperimentAssignment.bucket("x", "acc-" + i);
            assertTrue(b >= 0 && b < 100);
        });
    }
}
