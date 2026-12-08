package com.acme.invest.order.patterns.strategy;

import com.acme.invest.order.domain.model.OrderType;

import java.util.List;

/**
 * STRATEGY: one interchangeable algorithm per order type. Adding STOP or STOP_LIMIT means adding
 * a class, not editing a growing if/else in a service (open/closed principle).
 */
public interface OrderTypeValidator {

    OrderType supports();

    /** Returns violations instead of throwing so the API can report all problems at once. */
    List<String> validate(OrderDraft draft);
}
