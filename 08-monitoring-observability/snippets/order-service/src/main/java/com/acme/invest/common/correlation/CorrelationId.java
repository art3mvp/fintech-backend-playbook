package com.acme.invest.common.correlation;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Business correlation id, distinct from the W3C trace id.
 *
 * Why have both?
 *  - traceId is created by the tracer, may be sampled out, and changes when a flow crosses a
 *    boundary that does not propagate context (a batch job, an outbox relay, a third party).
 *  - correlationId is ours: created at the edge (or by the mobile app), stored with the order,
 *    copied into outbox rows and Kafka headers, so ONE id finds every log line of an order flow,
 *    even days later and even when the trace was not sampled.
 */
public final class CorrelationId {

    public static final String HEADER = "X-Correlation-Id";       // HTTP header
    public static final String KAFKA_HEADER = "acme-correlation-id";  // Kafka record header
    public static final String MDC_KEY = "correlationId";             // log field name

    // Accept only a conservative format: anything else is replaced. This blocks log injection
    // (newlines, fake JSON) and unbounded values coming from untrusted clients.
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9\\-]{8,64}");

    private CorrelationId() {
    }

    public static String sanitizeOrCreate(String candidate) {
        return candidate != null && VALID.matcher(candidate).matches()
                ? candidate
                : UUID.randomUUID().toString();
    }
}
