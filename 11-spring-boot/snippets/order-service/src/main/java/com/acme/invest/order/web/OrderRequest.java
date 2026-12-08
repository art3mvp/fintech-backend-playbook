package com.acme.invest.order.web;

import com.acme.invest.order.app.PlaceOrderCommand;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.UUID;

/**
 * API DTO, separate from the entity: the wire contract must not change when the table does.
 * Bean Validation runs because the controller parameter is annotated @Valid; failures become
 * MethodArgumentNotValidException -> 400 ProblemDetail (see ApiExceptionHandler).
 */
public record OrderRequest(
        @NotNull UUID accountId,
        @NotNull @Pattern(regexp = "^[A-Z]{2}[A-Z0-9]{9}[0-9]$", message = "must be a valid ISIN") String isin,
        @NotNull Side side,
        @NotNull OrderType type,
        @NotNull @Positive @Digits(integer = 13, fraction = 6) BigDecimal quantity,
        @Positive @Digits(integer = 13, fraction = 6) BigDecimal limitPrice,
        @NotNull @Pattern(regexp = "^[A-Z]{3}$", message = "must be an ISO 4217 code") String currency) {

    /** Cross-field rule: LIMIT needs a price, MARKET must not have one. */
    @JsonIgnore
    @AssertTrue(message = "limitPrice is required for LIMIT orders and forbidden for MARKET orders")
    public boolean isLimitPriceConsistent() {
        if (type == null) {
            return true; // @NotNull on type reports that problem
        }
        return (type == OrderType.LIMIT) == (limitPrice != null);
    }

    public PlaceOrderCommand toCommand() {
        return new PlaceOrderCommand(accountId, isin, side, type, quantity, limitPrice, Currency.getInstance(currency));
    }
}
