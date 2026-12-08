package com.acme.invest.idempotency;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.core.Ordered;

import java.time.Duration;

/**
 * acme.idempotency.* - documented in IDE autocompletion via spring-boot-configuration-processor.
 *
 * order: lower value = outer advice. @PreAuthorize (Spring Security) uses a small order, @Transactional
 * defaults to LOWEST_PRECEDENCE. The default below puts idempotency inside security and outside any
 * transaction.
 */
@ConfigurationProperties(prefix = "acme.idempotency")
public record IdempotencyProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("PT24H") Duration defaultTtl,
        @DefaultValue("idempotency_keys") String tableName,
        @DefaultValue("" + (Ordered.LOWEST_PRECEDENCE - 100)) int order) {

    public IdempotencyProperties {
        // The table name is concatenated into SQL, so only accept a plain identifier.
        if (!tableName.matches("[a-z_][a-z0-9_]{0,62}")) {
            throw new IllegalArgumentException("Invalid acme.idempotency.table-name: " + tableName);
        }
    }
}
