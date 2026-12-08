package com.acme.invest.common.correlation;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.record.TimestampType;
import org.slf4j.MDC;
import org.springframework.kafka.listener.RecordInterceptor;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;

/**
 * Spring Kafka RecordInterceptor for every @KafkaListener of the service (Spring Boot applies a
 * single RecordInterceptor bean to the auto-configured listener container factory).
 *
 * Two jobs:
 *  1. Restore the correlation id from the record header into the MDC, and remove it afterwards
 *     (consumer threads are long-lived: a leaked value would be attached to the next record).
 *  2. Record the AGE of each record when it is picked up (now - producer timestamp). Offset lag
 *     says "how many records behind"; record age says "how many seconds behind", which is what an
 *     SLO such as "fills visible within 5 s" needs. Requires CreateTime timestamps and roughly
 *     synchronised clocks (NTP / Amazon Time Sync).
 */
@Component
public class CorrelationIdRecordInterceptor implements RecordInterceptor<Object, Object> {

    private final MeterRegistry registry;
    private final Clock clock;

    public CorrelationIdRecordInterceptor(MeterRegistry registry, Clock clock) {
        this.registry = registry;
        this.clock = clock;
    }

    @Override
    public ConsumerRecord<Object, Object> intercept(ConsumerRecord<Object, Object> record,
                                                    Consumer<Object, Object> consumer) {
        Header header = record.headers().lastHeader(CorrelationId.KAFKA_HEADER);
        String correlationId = header == null
                ? null
                : CorrelationId.sanitizeOrCreate(new String(header.value(), StandardCharsets.UTF_8));
        if (correlationId != null) {
            MDC.put(CorrelationId.MDC_KEY, correlationId);
        }

        if (record.timestampType() == TimestampType.CREATE_TIME) {
            long ageMillis = Math.max(0, clock.millis() - record.timestamp());
            // Tag by topic only: partition and key would multiply series for little value.
            Timer.builder("acme.kafka.record.age")
                    .description("Age of a Kafka record when the listener starts processing it")
                    .tag("topic", record.topic())
                    .publishPercentileHistogram()
                    .maximumExpectedValue(Duration.ofMinutes(30))
                    .register(registry)              // returns the existing meter after the first call
                    .record(Duration.ofMillis(ageMillis));
        }
        return record;   // returning null would skip the record: never do that silently
    }

    @Override
    public void afterRecord(ConsumerRecord<Object, Object> record, Consumer<Object, Object> consumer) {
        MDC.remove(CorrelationId.MDC_KEY);
    }
}
