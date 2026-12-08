package com.acme.invest.experiment;

import java.util.List;

/**
 * Example usage: after a customer's first deposit, show (or not) a prompt to set up a monthly plan.
 * Hypothesis, metric and guardrails are agreed with Product and the analyst BEFORE starting:
 *  - primary metric: share of exposed accounts with an active recurring plan 30 days later;
 *  - guardrails: plans cancelled within 24h, support contacts, skipped executions for insufficient cash.
 */
public class FundingPromptExperiment {

    public static final Experiment DEFINITION = new Experiment("funding-prompt-v1", List.of(
            new Experiment.Variant("control", 50),
            new Experiment.Variant("prompt", 50)));

    private final ExperimentMetrics metrics;

    public FundingPromptExperiment(ExperimentMetrics metrics) {
        this.metrics = metrics;
    }

    /** Returns whether the app should show the prompt; records the exposure for the shown screen. */
    public boolean showPromptAfterFirstDeposit(String accountId) {
        String variant = ExperimentAssignment.assign(DEFINITION, accountId);
        metrics.exposure(DEFINITION.key(), variant); // both variants count as exposed: control "sees" the no-prompt screen
        // In production also publish an ExposureEvent(accountId, experiment, variant, timestamp) for analysis.
        return variant.equals("prompt");
    }

    /** Hook called when a recurring plan is created (e.g. from RecurringPlanService or an event consumer). */
    public void onRecurringPlanCreated(String accountId) {
        String variant = ExperimentAssignment.assign(DEFINITION, accountId); // same answer as at exposure time
        metrics.conversion(DEFINITION.key(), variant, "recurring_plan_created");
    }
}
