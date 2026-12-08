package com.acme.invest.order.flags;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Flags are technical debt with a timer. These tests turn "we should clean up flags" into a
 * failing build: a release flag past its removeBy date breaks CI until someone deletes it.
 */
class FlagHygieneTest {

    @Test
    void releaseFlagsHaveADeadlineThatHasNotPassed() {
        var today = LocalDate.now();
        Arrays.stream(Flag.values())
                .filter(f -> f.kind() == Flag.Kind.RELEASE)
                .forEach(f -> assertThat(f.removeBy())
                        .as("release flag %s must have a removeBy date in the future", f.key())
                        .isNotNull()
                        .isAfterOrEqualTo(today));
    }

    @Test
    void flagKeysAreUnique() {
        var keys = new HashSet<String>();
        Arrays.stream(Flag.values()).forEach(f -> assertThat(keys.add(f.key())).as(f.key()).isTrue());
    }
}
