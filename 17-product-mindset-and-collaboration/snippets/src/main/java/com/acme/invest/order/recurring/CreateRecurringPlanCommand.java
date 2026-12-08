package com.acme.invest.order.recurring;

import com.acme.invest.common.Money;

public record CreateRecurringPlanCommand(
        String accountId, String countryCode, boolean staff,
        String isin, Money amount, int dayOfMonth) {
}
