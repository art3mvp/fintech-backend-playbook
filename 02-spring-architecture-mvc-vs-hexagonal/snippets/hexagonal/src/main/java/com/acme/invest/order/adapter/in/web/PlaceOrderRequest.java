package com.acme.invest.order.adapter.in.web;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.math.BigDecimal;

/**
 * API contract (JSON). Deliberately separate from the domain: the API can evolve (v2, renamed
 * fields) without touching Order, and Order can be refactored without breaking clients.
 * Bean Validation here is SYNTACTIC only (present, well-formed); business rules are in Order.
 */
record PlaceOrderRequest(
        @NotBlank @Pattern(regexp = "[A-Z]{2}[A-Z0-9]{9}[0-9]") String isin,
        @NotNull Side side,
        @NotNull Type type,
        @NotNull @DecimalMin(value = "0", inclusive = false) BigDecimal quantity,
        @DecimalMin(value = "0", inclusive = false) BigDecimal limitPrice,
        @Pattern(regexp = "[A-Z]{3}") String currency) {

    // API enums are separate from domain enums on purpose: adding a domain value (e.g. STOP)
    // must not leak into the public contract before the API decides to expose it.
    enum Side { BUY, SELL }

    enum Type { MARKET, LIMIT }
}
