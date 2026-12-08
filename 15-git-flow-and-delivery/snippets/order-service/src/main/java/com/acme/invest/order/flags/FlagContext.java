package com.acme.invest.order.flags;

import java.util.Objects;

/**
 * Who/where a flag is evaluated for. accountId is the "targeting key": percentage rollouts
 * hash it so the SAME account always gets the SAME answer (no flapping between code paths
 * on consecutive orders). Never put PII here: it is often shipped to a third-party flag service.
 */
public record FlagContext(String accountId, String countryCode) {
    public FlagContext {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(countryCode, "countryCode");
    }

    /** For process-wide flags (kill switches) that do not depend on the caller. */
    public static FlagContext system() {
        return new FlagContext("system", "ZZ");
    }
}
