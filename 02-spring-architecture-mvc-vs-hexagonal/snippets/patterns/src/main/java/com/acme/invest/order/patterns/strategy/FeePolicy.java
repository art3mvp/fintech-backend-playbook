package com.acme.invest.order.patterns.strategy;

import com.acme.invest.order.domain.model.Money;

/**
 * STRATEGY for commissions. Pricing plans differ per country and per customer tier; each plan
 * is a FeePolicy. Functional interface, so simple policies can be lambdas.
 */
@FunctionalInterface
public interface FeePolicy {

    Money feeFor(OrderDraft draft, Money notional);

    static FeePolicy flat(Money fee) {
        return (draft, notional) -> fee;
    }
}
