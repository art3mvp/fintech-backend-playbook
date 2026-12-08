package com.acme.invest.portfolio.lambda;

import java.math.BigDecimal;

/** Port for applying a fill to the account's position and cash. An interface so the handler is unit-testable. */
public interface PositionUpdater {

    /**
     * Result of applying a fill. Returned to Powertools, which stores it as the idempotent response.
     * duplicate=true means the database-level guard found the fill already applied.
     */
    record ApplyResult(String fillId, String accountId, String isin, BigDecimal appliedQuantity, boolean duplicate) {}

    ApplyResult apply(FillExecuted fill);
}
