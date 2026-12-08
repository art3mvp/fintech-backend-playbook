package com.acme.invest.order.recurring;

/** Result of trying to execute one plan for one business date. */
public sealed interface ExecutionOutcome {

    record Executed(String orderId) implements ExecutionOutcome { }

    record Skipped(SkipReason reason) implements ExecutionOutcome { }

    /** A previous attempt for the same (planId, businessDate) already exists: retry-safe no-op. */
    record AlreadyProcessed() implements ExecutionOutcome { }

    enum SkipReason { INSUFFICIENT_CASH, PLAN_NOT_ACTIVE, FEATURE_DISABLED }
}
