package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.UUID;

/** A fill (execution report) consumed from executions.v1. */
public record Fill(
        UUID fillId,
        UUID orderId,
        BigDecimal quantity,
        BigDecimal price,
        Currency currency,
        String venue,            // MIC code, e.g. XETR: bounded set, safe as a metric tag
        boolean finalFill,       // true when the order becomes FILLED
        Instant executedAt) {
}
