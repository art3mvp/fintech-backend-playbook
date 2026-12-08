package com.acme.invest.order.app;

import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.UUID;

public record PlaceOrderCommand(UUID accountId, String isin, Side side, OrderType type,
                                BigDecimal quantity, BigDecimal limitPrice, Currency currency) {
}
