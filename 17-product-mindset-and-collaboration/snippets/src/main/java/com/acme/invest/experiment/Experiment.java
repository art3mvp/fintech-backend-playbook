package com.acme.invest.experiment;

import java.util.List;
import java.util.Objects;

/**
 * An experiment definition, e.g. "funding-prompt-2027q1" with variants control 50 / prompt 50.
 * Weights are integer percentages that must add up to 100, which keeps assignment exact and auditable.
 */
public record Experiment(String key, List<Variant> variants) {

    public record Variant(String name, int weightPercent) {
        public Variant {
            Objects.requireNonNull(name, "name");
            if (weightPercent < 0) throw new IllegalArgumentException("weight must be >= 0");
        }
    }

    public Experiment {
        Objects.requireNonNull(key, "key");
        variants = List.copyOf(variants);
        int total = variants.stream().mapToInt(Variant::weightPercent).sum();
        if (total != 100) {
            throw new IllegalArgumentException("variant weights must sum to 100, got " + total);
        }
    }
}
