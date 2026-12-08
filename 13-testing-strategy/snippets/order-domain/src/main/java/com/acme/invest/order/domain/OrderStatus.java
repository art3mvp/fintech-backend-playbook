package com.acme.invest.order.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * Order lifecycle: NEW -> VALIDATED -> ROUTED -> PARTIALLY_FILLED -> FILLED | CANCELLED | REJECTED.
 * The transition table lives in one place so that tests (example-based and property-based) can
 * be written against it, and so that adding a state forces a compile error in the switch.
 */
public enum OrderStatus {
    NEW, VALIDATED, ROUTED, PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED;

    public Set<OrderStatus> allowedNext() {
        return switch (this) {
            case NEW              -> EnumSet.of(VALIDATED, REJECTED, CANCELLED);
            case VALIDATED        -> EnumSet.of(ROUTED, REJECTED, CANCELLED);
            case ROUTED           -> EnumSet.of(PARTIALLY_FILLED, FILLED, REJECTED, CANCELLED);
            case PARTIALLY_FILLED -> EnumSet.of(PARTIALLY_FILLED, FILLED, CANCELLED); // a partial fill can be followed by more fills
            case FILLED, CANCELLED, REJECTED -> EnumSet.noneOf(OrderStatus.class);
        };
    }

    public boolean canTransitionTo(OrderStatus target) {
        return allowedNext().contains(target);
    }

    public boolean isTerminal() {
        return allowedNext().isEmpty();
    }
}
