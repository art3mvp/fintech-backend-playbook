package com.acme.invest.order.patterns.strategy;

import com.acme.invest.order.domain.model.OrderType;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Component
class LimitOrderValidator implements OrderTypeValidator {

    /** "Fat finger" guard: a limit more than 20% away from the market is probably a typo. */
    private static final BigDecimal MAX_DEVIATION = new BigDecimal("0.20");

    @Override
    public OrderType supports() {
        return OrderType.LIMIT;
    }

    @Override
    public List<String> validate(OrderDraft d) {
        var errors = new ArrayList<String>();
        if (d.limitPrice().isEmpty()) {
            errors.add("LIMIT order requires a limit price");
            return errors;
        }
        d.referencePrice().ifPresent(ref -> {
            var limit = d.limitPrice().get().amount();
            var deviation = limit.subtract(ref.amount()).abs()
                    .divide(ref.amount(), 6, java.math.RoundingMode.HALF_UP);
            if (deviation.compareTo(MAX_DEVIATION) > 0) {
                errors.add("Limit price deviates more than 20% from the market");
            }
        });
        return errors;
    }
}
