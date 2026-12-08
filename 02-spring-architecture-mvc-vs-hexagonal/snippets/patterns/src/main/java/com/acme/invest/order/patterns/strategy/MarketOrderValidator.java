package com.acme.invest.order.patterns.strategy;

import com.acme.invest.order.domain.model.OrderType;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
class MarketOrderValidator implements OrderTypeValidator {

    @Override
    public OrderType supports() {
        return OrderType.MARKET;
    }

    @Override
    public List<String> validate(OrderDraft d) {
        return d.limitPrice().isPresent()
                ? List.of("MARKET order must not carry a limit price")
                : List.of();
    }
}
