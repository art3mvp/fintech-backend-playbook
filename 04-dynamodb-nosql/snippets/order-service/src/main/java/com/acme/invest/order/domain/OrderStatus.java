package com.acme.invest.order.domain;

import java.util.EnumSet;
import java.util.Set;

/** NEW -> VALIDATED -> ROUTED -> PARTIALLY_FILLED -> FILLED | CANCELLED | REJECTED */
public enum OrderStatus {
    NEW, VALIDATED, ROUTED, PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED;

    /** "Open" drives the sparse open-orders index: only open orders carry GSI2/GSI3 keys. */
    public boolean isOpen() {
        return switch (this) {
            case NEW, VALIDATED, ROUTED, PARTIALLY_FILLED -> true;
            case FILLED, CANCELLED, REJECTED -> false;
        };
    }

    public Set<OrderStatus> allowedNext() {
        return switch (this) {
            case NEW -> EnumSet.of(VALIDATED, REJECTED, CANCELLED);
            case VALIDATED -> EnumSet.of(ROUTED, REJECTED, CANCELLED);
            case ROUTED -> EnumSet.of(PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED);
            case PARTIALLY_FILLED -> EnumSet.of(PARTIALLY_FILLED, FILLED, CANCELLED);
            case FILLED, CANCELLED, REJECTED -> EnumSet.noneOf(OrderStatus.class);
        };
    }

    public boolean canTransitionTo(OrderStatus next) {
        return allowedNext().contains(next);
    }
}
