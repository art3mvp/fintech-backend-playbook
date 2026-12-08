package com.acme.invest.order.api.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * Request body for POST /v1/accounts/{accountId}/orders.
 * <p>
 * accountId is NOT in the body: it comes from the path, and the caller's right to use it is checked
 * against the token (BOLA protection). Never trust an owner id that the client can freely put in a body.
 * <p>
 * Unknown properties are rejected globally (spring.jackson.deserialization.fail-on-unknown-properties=true)
 * so that a client sending {"status":"FILLED"} gets a 400 instead of silent mass assignment.
 */
public record CreateOrderRequest(
        @NotNull
        @Pattern(regexp = "^[A-Z]{2}[A-Z0-9]{9}[0-9]$", message = "must be a 12-character ISIN")
        String isin,

        @NotNull
        SideDto side,

        @NotNull
        OrderTypeDto type,

        @NotNull
        @Pattern(regexp = "^\\d{1,9}(\\.\\d{1,6})?$", message = "must be a positive decimal string (fractional shares allowed)")
        String quantity,

        @Valid  // cascade validation into MoneyDto
        MoneyDto limitPrice) {

    public enum SideDto { BUY, SELL }

    public enum OrderTypeDto { MARKET, LIMIT }

    /** Cross-field rule. Bean Validation reports it under the property name "limitPriceConsistent". */
    @JsonIgnore
    @AssertTrue(message = "limitPrice is required for LIMIT orders and forbidden for MARKET orders")
    public boolean isLimitPriceConsistent() {
        if (type == null) {
            return true;   // @NotNull on type already reports the real problem
        }
        return (type == OrderTypeDto.LIMIT) == (limitPrice != null);
    }
}
