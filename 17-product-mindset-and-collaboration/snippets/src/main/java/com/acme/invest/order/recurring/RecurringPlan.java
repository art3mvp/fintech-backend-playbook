package com.acme.invest.order.recurring;

import com.acme.invest.common.Money;

import java.util.UUID;

/** MVP shape from RFC-031: monthly, fixed amount, one instrument. */
public record RecurringPlan(
        UUID planId,
        String accountId,
        String isin,
        Money amount,
        int dayOfMonth,
        RecurringPlanStatus status,
        long version) { // optimistic locking for concurrent edits

    public RecurringPlan {
        if (dayOfMonth < 1 || dayOfMonth > 28) { // 1-28 avoids "31 February" in the MVP
            throw new IllegalArgumentException("dayOfMonth must be between 1 and 28");
        }
    }
}
