package com.acme.invest.common.events;

/**
 * Kafka header names used across Acme Invest. Headers are bytes; we always write UTF-8 strings.
 * Keep the set small and stable: headers are part of the contract just like the payload.
 */
public final class EventHeaders {

    public static final String EVENT_ID = "acme-event-id";
    public static final String EVENT_TYPE = "acme-event-type";
    public static final String SCHEMA_VERSION = "acme-schema-version";
    public static final String CORRELATION_ID = "acme-correlation-id";
    public static final String CAUSATION_ID = "acme-causation-id";
    public static final String SOURCE = "acme-source";
    // W3C trace context is propagated automatically by Micrometer/OpenTelemetry ("traceparent").

    private EventHeaders() {
    }
}
