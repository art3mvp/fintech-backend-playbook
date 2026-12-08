package com.acme.invest.order.domain;

import java.util.EnumSet;
import java.util.Set;

/** Order lifecycle: NEW -> VALIDATED -> ROUTED -> PARTIALLY_FILLED -> FILLED | CANCELLED | REJECTED. */
public enum OrderStatus {
    NEW, VALIDATED, ROUTED, PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED;

    public static final Set<OrderStatus> OPEN = EnumSet.of(NEW, VALIDATED, ROUTED, PARTIALLY_FILLED);

    public boolean canTransitionTo(OrderStatus next) {
        return switch (this) {
            case NEW -> next == VALIDATED || next == REJECTED || next == CANCELLED;
            case VALIDATED -> next == ROUTED || next == REJECTED || next == CANCELLED;
            case ROUTED -> next == PARTIALLY_FILLED || next == FILLED || next == CANCELLED || next == REJECTED;
            case PARTIALLY_FILLED -> next == PARTIALLY_FILLED || next == FILLED || next == CANCELLED;
            case FILLED, CANCELLED, REJECTED -> false;   // terminal
        };
    }
}
