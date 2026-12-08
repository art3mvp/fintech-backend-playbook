package com.acme.invest.order.api;

import com.acme.invest.order.api.dto.CreateOrderRequest;
import com.acme.invest.order.api.dto.MoneyDto;
import com.acme.invest.order.api.dto.OrderResponse;
import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderService.PlaceOrderCommand;

import java.math.BigDecimal;

/**
 * Hand-written mapping between wire DTOs and domain types.
 * Hand-written instead of MapStruct here because the mapping carries decisions (string decimals, enum
 * translation, which links to expose) that are clearer as code than as annotations. MapStruct is a fine choice
 * when the mapping is mostly 1:1 and large.
 */
final class OrderApiMapper {

    private OrderApiMapper() {
    }

    static PlaceOrderCommand toCommand(String accountId, CreateOrderRequest req, String idempotencyKey) {
        return new PlaceOrderCommand(
                accountId,
                req.isin(),
                Order.Side.valueOf(req.side().name()),          // API enum -> domain enum: decoupled on purpose
                Order.OrderType.valueOf(req.type().name()),
                new BigDecimal(req.quantity()),                 // already pattern-validated, cannot throw
                req.limitPrice() == null ? null : toMoney(req.limitPrice()),
                idempotencyKey);
    }

    static Money toMoney(MoneyDto dto) {
        return Money.of(dto.amount(), dto.currency());          // may throw IllegalArgumentException -> 400
    }

    static MoneyDto toDto(Money money) {
        // toPlainString: never "1E+3" scientific notation on the wire.
        return new MoneyDto(money.amount().toPlainString(), money.currency().getCurrencyCode());
    }

    static OrderResponse toResponse(Order order) {
        var self = new OrderResponse.Link("/v1/orders/" + order.orderId(), "GET");
        // Only advertise "cancel" when it is actually allowed: this is the one honest, useful bit of HATEOAS.
        var cancel = order.status().isTerminal()
                ? null
                : new OrderResponse.Link("/v1/orders/" + order.orderId() + "/cancel", "POST");
        return new OrderResponse(
                order.orderId().toString(),
                order.accountId(),
                order.isin(),
                order.side().name(),
                order.type().name(),
                order.quantity().toPlainString(),
                order.limitPrice() == null ? null : toDto(order.limitPrice()),
                order.status().name(),
                order.createdAt(),
                new OrderResponse.Links(self, cancel));
    }
}
