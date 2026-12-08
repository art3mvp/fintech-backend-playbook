package com.acme.invest.order.saga;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

/**
 * Persistent state of one PlaceOrder saga (one row per order). The orchestrator is stateless;
 * everything it needs to resume after a crash or redeploy lives here.
 */
@Entity
@Table(name = "place_order_saga")
public class PlaceOrderSagaState {

    public enum Step {
        RESERVING_CASH,
        EXECUTING,
        SETTLING,
        COMPENSATING,          // releasing cash after a failure before the pivot (execution)
        COMPLETED,
        REJECTED,              // failed before anything needed undoing
        COMPENSATED,           // failed and fully undone
        NEEDS_ATTENTION        // failed after the pivot: forward-recovery / operations
    }

    @Id
    @Column(name = "order_id")
    private UUID orderId;

    @Column(name = "account_id", nullable = false)
    private UUID accountId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Step step;

    @Column(name = "correlation_id", nullable = false)
    private UUID correlationId;

    /** When the current step times out (e.g. market close for a DAY order). Scanned by a scheduler. */
    @Column(name = "step_deadline")
    private Instant stepDeadline;

    @Column(name = "failure_reason")
    private String failureReason;

    @Version
    private long version;

    protected PlaceOrderSagaState() {
    }

    public PlaceOrderSagaState(UUID orderId, UUID accountId, UUID correlationId, Instant deadline) {
        this.orderId = orderId;
        this.accountId = accountId;
        this.correlationId = correlationId;
        this.step = Step.RESERVING_CASH;
        this.stepDeadline = deadline;
    }

    public void moveTo(Step next, Instant deadline) {
        this.step = next;
        this.stepDeadline = deadline;
    }

    public void fail(Step terminal, String reason) {
        this.step = terminal;
        this.failureReason = reason;
        this.stepDeadline = null;
    }

    public UUID getOrderId() { return orderId; }
    public UUID getAccountId() { return accountId; }
    public Step getStep() { return step; }
    public UUID getCorrelationId() { return correlationId; }
}
