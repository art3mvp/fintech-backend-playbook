package com.acme.invest.order.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * Order lifecycle: NEW -> VALIDATED -> ROUTED -> PARTIALLY_FILLED -> FILLED | CANCELLED | REJECTED.
 * The allowed transitions live next to the states so the rule cannot drift into services.
 */
public enum OrderStatus {
    NEW, VALIDATED, ROUTED, PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED;

    /** States in which the client can still cancel and the expiry job may act. */
    public static final Set<OrderStatus> OPEN = EnumSet.of(NEW, VALIDATED, ROUTED, PARTIALLY_FILLED);

    public boolean canTransitionTo(OrderStatus next) {
        return switch (this) {
            case NEW -> next == VALIDATED || next == REJECTED;
            case VALIDATED -> next == ROUTED || next == CANCELLED || next == REJECTED;
            case ROUTED -> next == PARTIALLY_FILLED || next == FILLED || next == CANCELLED || next == REJECTED;
            case PARTIALLY_FILLED -> next == PARTIALLY_FILLED || next == FILLED || next == CANCELLED;
            case FILLED, CANCELLED, REJECTED -> false; // terminal states
        };
    }

    public boolean isTerminal() {
        return this == FILLED || this == CANCELLED || this == REJECTED;
    }
}
