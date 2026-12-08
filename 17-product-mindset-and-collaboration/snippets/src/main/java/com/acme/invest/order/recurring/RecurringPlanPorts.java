package com.acme.invest.order.recurring;

import com.acme.invest.common.Money;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Outbound ports used by {@link RecurringPlanService}. Grouped in one holder to keep the snippet
 * short; in a real code base each would be its own file with an adapter (JPA/JDBC, REST client, Kafka).
 */
public final class RecurringPlanPorts {

    private RecurringPlanPorts() { }

    public interface RecurringPlanRepository {
        RecurringPlan save(RecurringPlan plan);

        /**
         * Inserts (planId, businessDate) with status PENDING under a UNIQUE constraint
         * (INSERT ... ON CONFLICT DO NOTHING, then read the row).
         * @return NEW if this call created the row, PENDING if an earlier attempt started but never
         *         finished (e.g. crash), COMPLETED if an earlier attempt reached a final outcome.
         */
        ExecutionClaim claimExecution(UUID planId, LocalDate businessDate);

        void markExecution(UUID planId, LocalDate businessDate, ExecutionOutcome outcome);
    }

    public enum ExecutionClaim { NEW, PENDING, COMPLETED }

    public interface CashReservationClient {
        /** Idempotent on {@code idempotencyKey}: repeating the call returns the original result. */
        ReservationResult reserve(String idempotencyKey, String accountId, Money amount);
    }

    public interface OrderPlacement {
        /** Creates a MARKET BUY by amount; {@code clientOrderId} is the idempotency key. Returns orderId. */
        String placeBuyByAmount(String clientOrderId, String accountId, String isin, Money amount);
    }
}
