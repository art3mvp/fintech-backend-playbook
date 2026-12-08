package com.acme.invest.portfolio.cash;

import com.acme.invest.shared.Money;

import java.util.UUID;

/** Unchecked on purpose: @Transactional rolls back on RuntimeException by default. */
public class InsufficientFundsException extends RuntimeException {

    public InsufficientFundsException(UUID accountId, Money requested) {
        super("Insufficient available cash on account %s for %s %s"
                .formatted(accountId, requested.amount().toPlainString(), requested.currency().getCurrencyCode()));
    }
}
