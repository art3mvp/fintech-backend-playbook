package com.acme.invest.order.patterns.decorator;

import com.acme.invest.order.domain.model.Money;
import com.acme.invest.order.domain.model.Side;
import com.acme.invest.order.patterns.strategy.FeePolicy;
import com.acme.invest.order.patterns.strategy.OrderDraft;

import java.math.BigDecimal;
import java.util.function.Predicate;

/**
 * DECORATOR: adds a behaviour to any FeePolicy without modifying it. Some countries levy a
 * financial transaction tax on buys of certain domestic shares; scope and rate vary by country
 * and change over time, so both come from configuration (check the current rules, do not
 * hard-code). Decorators stack: tax(stampDuty(basePlan)).
 */
public final class TransactionTaxFeePolicy implements FeePolicy {

    private final FeePolicy delegate;
    private final BigDecimal taxRate;
    private final Predicate<OrderDraft> appliesTo;

    public TransactionTaxFeePolicy(FeePolicy delegate, BigDecimal taxRate, Predicate<OrderDraft> appliesTo) {
        this.delegate = delegate;
        this.taxRate = taxRate;
        this.appliesTo = appliesTo;
    }

    @Override
    public Money feeFor(OrderDraft draft, Money notional) {
        var base = delegate.feeFor(draft, notional);
        if (draft.side() == Side.BUY && appliesTo.test(draft)) {
            return base.add(notional.multiply(taxRate));
        }
        return base;
    }
}
