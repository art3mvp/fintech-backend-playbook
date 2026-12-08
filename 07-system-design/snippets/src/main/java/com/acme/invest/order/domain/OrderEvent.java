package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * Everything that can happen to an order. Sealed, so the compiler forces every
 * {@code switch} over events to handle every case: adding a new event type breaks the
 * build instead of being silently ignored at runtime.
 */
public sealed interface OrderEvent {

    Instant occurredAt();

    /** Cash/position reservation succeeded and static checks passed. */
    record Validated(Instant occurredAt) implements OrderEvent {}

    /** Business rejection (insufficient funds, market closed, venue reject). Not an error. */
    record Rejected(String reason, Instant occurredAt) implements OrderEvent {
        public Rejected {
            Objects.requireNonNull(reason, "reason");
        }
    }

    /** Execution-service handed the order to a venue/executing broker. */
    record Routed(String venueOrderId, Instant occurredAt) implements OrderEvent {}

    /**
     * One execution report. {@code fillId} is the venue's execution id: it is the dedup key,
     * because venues and FIX sessions can resend the same execution after a reconnect.
     */
    record Filled(String fillId, BigDecimal quantity, BigDecimal price, Instant occurredAt) implements OrderEvent {
        public Filled {
            Objects.requireNonNull(fillId, "fillId");
            if (quantity.signum() <= 0) {
                throw new IllegalArgumentException("fill quantity must be positive");
            }
            if (price.signum() <= 0) {
                throw new IllegalArgumentException("fill price must be positive");
            }
        }
    }

    /** Cancel confirmed by the venue (or local cancel before routing, or DAY expiry). */
    record Cancelled(String reason, Instant occurredAt) implements OrderEvent {}
}
