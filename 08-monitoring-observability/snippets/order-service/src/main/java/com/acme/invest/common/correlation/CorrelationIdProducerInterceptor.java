package com.acme.invest.common.correlation;

import org.apache.kafka.clients.producer.ProducerInterceptor;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.slf4j.MDC;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Kafka client interceptor: copies the correlation id from the MDC into a record header.
 *
 * Registered with: spring.kafka.producer.properties[interceptor.classes]=<this class>.
 * Kafka instantiates it (not Spring), so it must have a no-arg constructor and no Spring deps.
 *
 * onSend runs on the thread that calls send(), so the MDC of the request is visible here.
 * CAVEAT, and a classic interview follow-up: with a transactional outbox the record is sent later
 * by the relay thread, which has NO request MDC. The outbox row must therefore store the
 * correlation id (and the traceparent) as columns, and the relay sets the headers explicitly.
 * This interceptor only covers direct sends; it never overwrites a header that is already set.
 *
 * Trace context ("traceparent") is NOT handled here: with
 * spring.kafka.template.observation-enabled=true, Spring Kafka injects it via Micrometer Tracing.
 */
public class CorrelationIdProducerInterceptor implements ProducerInterceptor<Object, Object> {

    @Override
    public ProducerRecord<Object, Object> onSend(ProducerRecord<Object, Object> record) {
        String correlationId = MDC.get(CorrelationId.MDC_KEY);
        if (correlationId != null && record.headers().lastHeader(CorrelationId.KAFKA_HEADER) == null) {
            record.headers().add(CorrelationId.KAFKA_HEADER, correlationId.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    @Override
    public void onAcknowledgement(RecordMetadata metadata, Exception exception) {
        // Runs on the producer I/O thread: keep it trivial, never block or log per record here.
    }

    @Override
    public void close() {
    }

    @Override
    public void configure(Map<String, ?> configs) {
    }
}
