package com.acme.invest.order.controller.dto;

import com.acme.invest.order.entity.OrderEntity;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.math.BigDecimal;

/** Note the import of the ENTITY enums: the public API contract is now coupled to the table. */
public record PlaceOrderRequest(
        @NotBlank @Pattern(regexp = "[A-Z]{2}[A-Z0-9]{9}[0-9]") String isin,
        @NotNull OrderEntity.Side side,
        @NotNull OrderEntity.OrderType type,
        @NotNull @DecimalMin(value = "0", inclusive = false) BigDecimal quantity,
        @DecimalMin(value = "0", inclusive = false) BigDecimal limitPrice,
        @Pattern(regexp = "[A-Z]{3}") String currency) {
}
