package com.acme.invest.order.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.RetryListener;
import org.springframework.kafka.support.serializer.DeserializationException;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * Poison-message protection for the executions.v1 consumer, plus the telemetry that makes it
 * visible. This is the fix from the worked incident in incident-response.md.
 *
 * Without a bounded retry + dead-letter topic, ONE malformed record blocks its partition forever:
 * the consumer retries the same offset, lag grows on that partition only, and every later fill
 * on that partition (other customers' orders) is stuck behind it.
 */
@Configuration(proxyBeanMethods = false)
class KafkaErrorHandlingConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaErrorHandlingConfig.class);

    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaOperations<Object, Object> kafkaOperations,
                                          MeterRegistry registry) {
        // Dead-letter topic per consumer group: replay tooling knows who failed and where.
        // Negative partition = let the producer pick, so the DLT can have fewer partitions.
        var recoverer = new DeadLetterPublishingRecoverer(kafkaOperations,
                (record, ex) -> new TopicPartition(record.topic() + ".order-service.dlt", -1));

        // Bounded retries for transient failures (DB failover, throttling): ~0.5s, 1s, 2s, 4s.
        var backOff = new ExponentialBackOff(500L, 2.0);
        backOff.setMaxElapsedTime(8_000L);

        var handler = new DefaultErrorHandler(recoverer, backOff);
        // Retrying cannot fix bad bytes or a contract violation: dead-letter immediately.
        handler.addNotRetryableExceptions(DeserializationException.class, IllegalArgumentException.class);

        handler.setRetryListeners(new RetryListener() {
            @Override
            public void failedDelivery(ConsumerRecord<?, ?> record, Exception ex, int deliveryAttempt) {
                // WARN, not ERROR: a retry that later succeeds is not an incident.
                log.atWarn()
                        .setMessage("Kafka record processing failed, will retry")
                        .addKeyValue("topic", record.topic())
                        .addKeyValue("partition", record.partition())
                        .addKeyValue("offset", record.offset())
                        .addKeyValue("attempt", deliveryAttempt)
                        .addKeyValue("exception", ex.getClass().getSimpleName())
                        .log();
            }

            @Override
            public void recovered(ConsumerRecord<?, ?> record, Exception ex) {
                // This IS worth a page if the rate is non-zero for a fills topic: alert rule
                // AcmeKafkaDeadLetteredRecords in acme-invest-alerts.yaml.
                Counter.builder("acme.kafka.dead.lettered")
                        .description("Records sent to a dead-letter topic after retries")
                        .tag("topic", record.topic())
                        .tag("exception", rootCause(ex).getClass().getSimpleName())  // class name: bounded
                        .register(registry)
                        .increment();
                log.atError()
                        .setMessage("Kafka record dead-lettered")
                        .addKeyValue("topic", record.topic())
                        .addKeyValue("partition", record.partition())
                        .addKeyValue("offset", record.offset())
                        .setCause(ex)
                        .log();
            }
        });
        return handler;
    }

    private static Throwable rootCause(Throwable t) {
        Throwable current = t;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }
}
