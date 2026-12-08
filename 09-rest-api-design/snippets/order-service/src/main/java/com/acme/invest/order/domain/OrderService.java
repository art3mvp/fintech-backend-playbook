package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Application-service port used by the REST layer. The implementation (validation against buying power,
 * persistence, outbox event to orders.v1) lives elsewhere in the playbook; the API layer only needs this contract.
 */
public interface OrderService {

    Order place(PlaceOrderCommand command);

    Optional<Order> find(UUID orderId);

    OrderSlice list(OrderQuery query);

    /**
     * @param expectedVersion version the client last saw (from If-Match); mismatch -> {@link VersionMismatchException}
     */
    CancelOutcome cancel(UUID orderId, long expectedVersion);

    /** Amend quantity and/or limit price of a working LIMIT order. Null = leave unchanged. */
    Order amend(UUID orderId, long expectedVersion, BigDecimal newQuantity, Money newLimitPrice);

    record PlaceOrderCommand(
            String accountId,
            String isin,
            Order.Side side,
            Order.OrderType type,
            BigDecimal quantity,
            Money limitPrice,
            String idempotencyKey) {   // stored on the order row as a uniqueness backstop, see idempotency-keys.md
    }

    /** Keyset position: "give me orders strictly older than (createdAt, orderId)". */
    record OrderQuery(
            String accountId,
            Set<Order.OrderStatus> statuses,   // empty = any
            Instant createdAtBefore,           // keyset position, null on first page
            UUID orderIdBefore,
            int limit) {
    }

    record OrderSlice(List<Order> items, boolean hasMore) {
    }

    /** Cancel is synchronous before routing and asynchronous once the order sits at the market. */
    sealed interface CancelOutcome permits CancelOutcome.Cancelled, CancelOutcome.CancelRequested {
        Order order();

        record Cancelled(Order order) implements CancelOutcome { }

        /** The cancel was sent to the venue; the final state (CANCELLED or FILLED) arrives later. */
        record CancelRequested(Order order) implements CancelOutcome { }
    }
}
