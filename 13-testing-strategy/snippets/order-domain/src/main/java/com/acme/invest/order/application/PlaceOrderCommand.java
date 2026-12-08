package com.acme.invest.order.application;

import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;

import java.math.BigDecimal;

public record PlaceOrderCommand(String accountId, String isin, Side side, OrderType type,
                                BigDecimal quantity, Money limitPrice) {}
