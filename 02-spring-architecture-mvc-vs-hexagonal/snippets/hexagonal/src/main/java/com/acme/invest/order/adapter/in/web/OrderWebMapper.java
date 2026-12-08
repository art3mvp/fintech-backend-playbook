package com.acme.invest.order.adapter.in.web;

import com.acme.invest.order.application.port.in.PlaceOrderCommand;
import com.acme.invest.order.application.port.in.PlaceOrderResult;
import com.acme.invest.order.domain.model.AccountId;
import com.acme.invest.order.domain.model.Isin;
import com.acme.invest.order.domain.model.Money;
import com.acme.invest.order.domain.model.OrderType;
import com.acme.invest.order.domain.model.Quantity;
import com.acme.invest.order.domain.model.Side;
import org.springframework.stereotype.Component;

import java.util.Currency;

/**
 * Hand-written mapper. MapStruct would generate this; for a handful of fields explicit code
 * is easier to read and debug. This class IS the "mapping cost" of hexagonal: count it honestly.
 */
@Component
class OrderWebMapper {

    PlaceOrderCommand toCommand(String accountId, PlaceOrderRequest r) {
        if (r.limitPrice() != null && r.currency() == null) {
            throw new IllegalArgumentException("currency is required when limitPrice is set");
        }
        Money limitPrice = r.limitPrice() == null ? null
                : new Money(r.limitPrice(), Currency.getInstance(r.currency()));
        return new PlaceOrderCommand(
                new AccountId(accountId),
                new Isin(r.isin()),
                switch (r.side()) { case BUY -> Side.BUY; case SELL -> Side.SELL; },
                switch (r.type()) { case MARKET -> OrderType.MARKET; case LIMIT -> OrderType.LIMIT; },
                new Quantity(r.quantity()),
                limitPrice);
    }

    OrderResponse toResponse(PlaceOrderResult result) {
        return new OrderResponse(result.orderId().toString(), result.status().name(), result.createdAt());
    }
}
