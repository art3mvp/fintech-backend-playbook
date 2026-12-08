package com.acme.invest.order.api.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * Wire format for money: {"amount": "185.20", "currency": "EUR"}.
 * The amount is a STRING on purpose: JSON numbers are parsed as IEEE-754 doubles by many clients
 * (JavaScript, some Python/Go defaults), which silently corrupts values like 0.1 + 0.2.
 */
public record MoneyDto(
        @NotNull
        @Pattern(regexp = "^-?\\d{1,15}(\\.\\d{1,8})?$", message = "must be a decimal string, e.g. \"185.20\"")
        String amount,

        @NotNull
        @Pattern(regexp = "^[A-Z]{3}$", message = "must be an ISO 4217 alphabetic code, e.g. \"EUR\"")
        String currency) {
}
