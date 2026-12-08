package com.acme.invest.order.domain;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Order lifecycle as an explicit state machine.
 *
 * NEW -> VALIDATED -> ROUTED -> PARTIALLY_FILLED -> FILLED | CANCELLED | REJECTED
 *
 * The transition table is the single source of truth: every write path (REST, Kafka consumer,
 * reconciliation job) goes through {@link #canTransitionTo}, so an out-of-order or duplicated
 * event can never move an order "backwards" (e.g. FILLED -> ROUTED).
 *
 * Expiry of DAY orders is modelled as CANCELLED with a reason, to keep the brief's state set.
 * A real broker usually adds PENDING_CANCEL (cancel sent, venue not yet confirmed) and EXPIRED.
 */
public enum OrderStatus {
    NEW,
    VALIDATED,
    ROUTED,
    PARTIALLY_FILLED,
    FILLED,
    CANCELLED,
    REJECTED;

    // Built in a static block because enum constants cannot reference each other in constructors.
    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED = new EnumMap<>(OrderStatus.class);

    static {
        ALLOWED.put(NEW, EnumSet.of(VALIDATED, REJECTED));
        ALLOWED.put(VALIDATED, EnumSet.of(ROUTED, REJECTED, CANCELLED));
        // A venue can reject after routing (e.g. price band breach), or fill/cancel.
        ALLOWED.put(ROUTED, EnumSet.of(PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED));
        // Self-loop: each additional partial fill keeps the status; cancel applies to the remainder only.
        ALLOWED.put(PARTIALLY_FILLED, EnumSet.of(PARTIALLY_FILLED, FILLED, CANCELLED));
        ALLOWED.put(FILLED, EnumSet.noneOf(OrderStatus.class));
        ALLOWED.put(CANCELLED, EnumSet.noneOf(OrderStatus.class));
        ALLOWED.put(REJECTED, EnumSet.noneOf(OrderStatus.class));
    }

    public boolean canTransitionTo(OrderStatus target) {
        return ALLOWED.get(this).contains(target);
    }

    public boolean isTerminal() {
        return ALLOWED.get(this).isEmpty();
    }

    /** The client may request a cancel only while the order can still end up CANCELLED. */
    public boolean isCancellable() {
        return canTransitionTo(CANCELLED);
    }
}
