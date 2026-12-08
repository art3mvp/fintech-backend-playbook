package com.acme.invest.order.patterns.strategy;

import com.acme.invest.order.domain.model.OrderType;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Strategy registry. Spring injects every OrderTypeValidator bean as a List; we index them by
 * type and FAIL AT STARTUP if one is missing or duplicated, instead of at the first order.
 */
@Component
public class OrderValidators {

    private final Map<OrderType, OrderTypeValidator> byType;

    public OrderValidators(List<OrderTypeValidator> validators) {
        this.byType = validators.stream().collect(Collectors.toMap(
                OrderTypeValidator::supports, Function.identity(),
                (a, b) -> { throw new IllegalStateException("Two validators for " + a.supports()); },
                () -> new EnumMap<>(OrderType.class)));
        for (var type : OrderType.values()) {
            if (!byType.containsKey(type)) {
                throw new IllegalStateException("No validator registered for " + type);
            }
        }
    }

    public List<String> validate(OrderDraft draft) {
        return byType.get(draft.type()).validate(draft);
    }
}
