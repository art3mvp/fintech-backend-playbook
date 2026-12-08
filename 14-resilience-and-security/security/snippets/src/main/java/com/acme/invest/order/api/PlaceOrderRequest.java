package com.acme.invest.order.api;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * Inbound DTO for POST /v1/accounts/{accountId}/orders.
 *
 * Mass assignment defence (API3:2023): this record contains ONLY what a customer may choose. There is no
 * accountId (comes from the path and is ownership-checked), no status, no orderId, no fees, no createdAt.
 * The JPA entity is never bound from the request. Combine with
 * spring.jackson.deserialization.fail-on-unknown-properties=true so {"status":"FILLED"} is rejected, not ignored.
 *
 * Validation is an allowlist: we describe what a good value looks like instead of trying to spot bad ones.
 */
public record PlaceOrderRequest(

        @NotBlank @Size(max = 64)
        @Pattern(regexp = "[A-Za-z0-9-]{1,64}")
        String clientOrderId,                  // client-generated, also the natural idempotency key

        @NotNull
        @Pattern(regexp = "[A-Z]{2}[A-Z0-9]{9}[0-9]", message = "must be an ISIN") // structure only; check digit validated in the domain
        String isin,

        @NotNull Side side,
        @NotNull OrderType type,

        @NotNull
        @DecimalMin(value = "0", inclusive = false)
        @Digits(integer = 12, fraction = 8)    // fractional shares allowed, but bounded
        BigDecimal quantity,

        @DecimalMin(value = "0", inclusive = false)
        @Digits(integer = 12, fraction = 6)
        BigDecimal limitPrice,                 // currency is the instrument's trading currency, resolved server-side

        @Pattern(regexp = "[A-Z]{3}")
        String limitPriceCurrency
) {
    public enum Side { BUY, SELL }
    public enum OrderType { MARKET, LIMIT }

    /** Cross-field rule. Bean Validation treats isXxx() as a property, so it reports "limitPriceConsistent". */
    @AssertTrue(message = "LIMIT orders need limitPrice and currency; MARKET orders must not have them")
    public boolean isLimitPriceConsistent() {
        if (type == null) return true; // @NotNull on type reports that case
        return switch (type) {
            case LIMIT -> limitPrice != null && limitPriceCurrency != null;
            case MARKET -> limitPrice == null && limitPriceCurrency == null;
        };
    }
}
