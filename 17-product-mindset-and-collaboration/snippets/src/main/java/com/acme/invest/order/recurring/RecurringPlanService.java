package com.acme.invest.order.recurring;

import com.acme.invest.flags.FeatureFlags;
import com.acme.invest.flags.FlagContext;
import com.acme.invest.flags.FlagKey;
import com.acme.invest.order.recurring.ExecutionOutcome.AlreadyProcessed;
import com.acme.invest.order.recurring.ExecutionOutcome.Executed;
import com.acme.invest.order.recurring.ExecutionOutcome.SkipReason;
import com.acme.invest.order.recurring.ExecutionOutcome.Skipped;
import com.acme.invest.order.recurring.RecurringPlanPorts.CashReservationClient;
import com.acme.invest.order.recurring.RecurringPlanPorts.ExecutionClaim;
import com.acme.invest.order.recurring.RecurringPlanPorts.OrderPlacement;
import com.acme.invest.order.recurring.RecurringPlanPorts.RecurringPlanRepository;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.UUID;

/**
 * New recurring-investment flow (RFC-031), released behind {@link FlagKey#RECURRING_INVESTMENTS}.
 *
 * Flag rules applied here:
 *  - one decision point per entry into the new flow (create, execute), not scattered checks;
 *  - evaluated on the command side (order-service), so downstream consumers never see half-on states;
 *  - safe default is OFF (the FeatureFlags port guarantees it when the provider fails);
 *  - existing manual order flow is untouched, so "flag off" == today's behaviour.
 */
@Service
public class RecurringPlanService {

    private final FeatureFlags flags;
    private final RecurringPlanRepository plans;
    private final CashReservationClient cash;
    private final OrderPlacement orders;

    public RecurringPlanService(FeatureFlags flags, RecurringPlanRepository plans,
                                CashReservationClient cash, OrderPlacement orders) {
        this.flags = flags;
        this.plans = plans;
        this.cash = cash;
        this.orders = orders;
    }

    public RecurringPlan createPlan(CreateRecurringPlanCommand cmd) {
        var context = new FlagContext(cmd.accountId(), cmd.countryCode(), cmd.staff());
        if (!flags.isEnabled(FlagKey.RECURRING_INVESTMENTS, context)) {
            throw new FeatureNotEnabledException(FlagKey.RECURRING_INVESTMENTS.key());
        }
        if (!cmd.amount().isPositive()) {
            throw new IllegalArgumentException("amount must be positive");
        }
        var plan = new RecurringPlan(UUID.randomUUID(), cmd.accountId(), cmd.isin(), cmd.amount(),
                cmd.dayOfMonth(), RecurringPlanStatus.ACTIVE, 0L);
        return plans.save(plan);
    }

    /**
     * Executes one plan for one business date. Safe to call any number of times for the same
     * (plan, date): the scheduler is at-least-once, the effect is exactly-once (ADR-0012).
     */
    public ExecutionOutcome execute(RecurringPlan plan, FlagContext context, LocalDate businessDate) {
        // Kill switch for the whole feature: flag off stops new executions immediately.
        if (!flags.isEnabled(FlagKey.RECURRING_INVESTMENTS, context)) {
            return new Skipped(SkipReason.FEATURE_DISABLED); // not recorded: can run once re-enabled
        }
        if (plans.claimExecution(plan.planId(), businessDate) == ExecutionClaim.COMPLETED) {
            return new AlreadyProcessed(); // duplicate trigger after success: no side effects
        }
        // NEW or PENDING: (re)do the work. PENDING means a previous attempt crashed midway; returning
        // "already processed" there would silently miss the customer's investment. Redoing is safe
        // because every downstream call is idempotent on the same key, even if two instances race.
        ExecutionOutcome outcome = switch (plan.status()) {
            case PAUSED, CANCELLED -> new Skipped(SkipReason.PLAN_NOT_ACTIVE);
            case ACTIVE -> reserveAndPlace(plan, businessDate);
        };
        plans.markExecution(plan.planId(), businessDate, outcome); // notification is driven from this state change
        return outcome;
    }

    private ExecutionOutcome reserveAndPlace(RecurringPlan plan, LocalDate businessDate) {
        String idempotencyKey = plan.planId() + ":" + businessDate; // same key for every downstream call
        return switch (cash.reserve(idempotencyKey, plan.accountId(), plan.amount())) {
            case ReservationResult.InsufficientCash ignored -> new Skipped(SkipReason.INSUFFICIENT_CASH);
            case ReservationResult.Reserved reserved -> new Executed(
                    orders.placeBuyByAmount(idempotencyKey, plan.accountId(), plan.isin(), plan.amount()));
        };
    }
}
