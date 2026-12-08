package com.acme.invest.order.patterns.strategy;

import com.acme.invest.order.domain.model.Isin;
import com.acme.invest.order.domain.model.Money;
import com.acme.invest.order.domain.model.OrderType;
import com.acme.invest.order.domain.model.Quantity;
import com.acme.invest.order.domain.model.Side;

import java.util.Optional;

/** Unvalidated order input used by the pattern examples. */
public record OrderDraft(Isin isin, Side side, OrderType type, Quantity quantity,
                         Optional<Money> limitPrice, Optional<Money> referencePrice) {
}
