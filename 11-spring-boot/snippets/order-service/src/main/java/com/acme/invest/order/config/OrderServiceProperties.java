package com.acme.invest.order.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.Currency;
import java.util.Set;

/**
 * Type-safe, immutable, validated configuration bound from acme.orders.*.
 * - Record => constructor binding (no setters, no partially-initialised state).
 * - @Validated => the context FAILS TO START if a value is missing or invalid (fail fast at deploy
 *   time, not at 3am on the first order that needs the value).
 * - @Valid on nested records cascades validation into them.
 * - Relaxed binding: acme.orders.quote-max-age, ACME_ORDERS_QUOTEMAXAGE (env var) all map here.
 * - Duration accepts "2s", "500ms", "PT2S"; Currency accepts "EUR" (core conversion service).
 * - spring-boot-configuration-processor generates metadata so the IDE autocompletes these keys.
 */
@Validated
@ConfigurationProperties(prefix = "acme.orders")
public record OrderServiceProperties(
        @NotEmpty Set<Currency> supportedCurrencies,
        @DefaultValue("true") boolean marketOrdersEnabled,
        @NotNull Duration quoteMaxAge,
        @NotNull Duration limitOrderTtl,
        @NotBlank String expiryCron,
        @Valid @NotNull Limits limits,
        @Valid @NotNull Pricing pricing) {

    public record Limits(
            @NotNull @Positive BigDecimal maxNotionalPerOrder,
            @Positive int maxOpenOrdersPerAccount) {
    }

    public record Pricing(
            @NotNull URI baseUrl,
            @NotNull Duration connectTimeout,
            @NotNull Duration readTimeout) {
    }
}
