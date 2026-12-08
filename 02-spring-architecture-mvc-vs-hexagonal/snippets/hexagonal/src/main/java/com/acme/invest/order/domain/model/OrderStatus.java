package com.acme.invest.order.domain.model;

import java.util.Set;

/**
 * Order lifecycle: NEW -> VALIDATED -> ROUTED -> PARTIALLY_FILLED -> FILLED | CANCELLED | REJECTED.
 * The allowed transitions live next to the states, so the rule exists in exactly one place.
 */
public enum OrderStatus {
    NEW, VALIDATED, ROUTED, PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED;

    public boolean canTransitionTo(OrderStatus target) {
        return allowedNext().contains(target);
    }

    private Set<OrderStatus> allowedNext() {
        // Pattern matching for switch over an enum: the compiler checks exhaustiveness.
        return switch (this) {
            case NEW -> Set.of(VALIDATED, REJECTED);
            case VALIDATED -> Set.of(ROUTED, CANCELLED, REJECTED);
            case ROUTED -> Set.of(PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED);
            case PARTIALLY_FILLED -> Set.of(PARTIALLY_FILLED, FILLED, CANCELLED);
            case FILLED, CANCELLED, REJECTED -> Set.of(); // terminal states
        };
    }

    public boolean isTerminal() {
        return allowedNext().isEmpty();
    }
}
