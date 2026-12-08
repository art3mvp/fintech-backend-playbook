package com.acme.invest.i18n;

import org.springframework.http.HttpStatus;

/**
 * Stable, language-neutral error codes: the CONTRACT of the API.
 * Clients switch on {@code code}; the localized {@code title}/{@code detail} are a convenience for
 * clients that have no translation of their own (back-office tools, partners, logs).
 * Renaming a code is a breaking change; rewording a message is not.
 */
public enum ApiErrorCode {
    INSUFFICIENT_FUNDS(HttpStatus.UNPROCESSABLE_ENTITY),
    PRODUCT_NOT_AVAILABLE_IN_COUNTRY(HttpStatus.UNPROCESSABLE_ENTITY),
    MARKET_CLOSED(HttpStatus.CONFLICT),
    TAX_WRAPPER_ALLOWANCE_EXCEEDED(HttpStatus.UNPROCESSABLE_ENTITY),
    FX_RATE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE);

    private final HttpStatus status;

    ApiErrorCode(HttpStatus status) {
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }

    /** Message keys follow one convention so translators and tests can find them: error.<code>.title / .detail */
    public String titleKey() {
        return "error." + name() + ".title";
    }

    public String detailKey() {
        return "error." + name() + ".detail";
    }
}
