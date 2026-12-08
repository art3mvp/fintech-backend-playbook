package com.acme.invest.experiment;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Operational metrics for a running experiment, exported via Micrometer (e.g. to Prometheus or
 * CloudWatch). They answer "is the experiment healthy?" in real time:
 *  - exposures per variant -> detect sample ratio mismatch (planned 50/50, observed 53/47 = bug);
 *  - conversions per variant -> rough trend and guardrails on the dashboard.
 *
 * They are NOT the source for the final decision. The analysis (per-account conversion, significance,
 * confidence intervals) is done by the data team from exposure/conversion EVENTS with the account id
 * in the analytics store. Account ids must never become metric tags: unbounded cardinality would
 * overload the metrics backend, and metrics systems are the wrong place for personal identifiers.
 */
@Component
public class ExperimentMetrics {

    private final MeterRegistry registry;

    public ExperimentMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /** Call once when the user actually SEES the variant, not when they are assigned. */
    public void exposure(String experimentKey, String variant) {
        counter("experiment_exposures", experimentKey, variant).increment();
    }

    /** Call when the primary metric event happens, e.g. a recurring plan is created. */
    public void conversion(String experimentKey, String variant, String goal) {
        Counter.builder("experiment_conversions")
                .description("Primary-goal events per experiment variant")
                .tag("experiment", experimentKey) // bounded: a handful of live experiments
                .tag("variant", variant)          // bounded: 2-4 variants
                .tag("goal", goal)                // bounded: predefined goal names
                .register(registry)               // returns the existing meter if already registered
                .increment();
    }

    private Counter counter(String name, String experimentKey, String variant) {
        return Counter.builder(name)
                .description("Users exposed per experiment variant")
                .tag("experiment", experimentKey)
                .tag("variant", variant)
                .register(registry);
    }
}
