package com.acme.invest.portfolio.config;

import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Corrected version of AI example #5 (see verification.md).
 *
 * Instead of try/catch/log inside the listener (which commits the offset and loses the event),
 * failures propagate to the container's error handler: transient errors are retried with backoff,
 * then the record goes to a dead-letter topic where it is alerted on and replayed after a fix.
 * Spring Boot wires a single CommonErrorHandler bean into the auto-configured listener factory.
 */
@Configuration
public class KafkaErrorHandlingConfig {

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaOperations<Object, Object> template) {
        var recoverer = new DeadLetterPublishingRecoverer(template,
                // explicit DLT name; partition -1 lets the producer choose, so the DLT
                // does not need the same partition count as the source topic
                (record, ex) -> new TopicPartition(record.topic() + ".dlt", -1));

        // 3 retries, 1s apart, then dead-letter. Tune with the team; check current defaults in the docs.
        var handler = new DefaultErrorHandler(recoverer, new FixedBackOff(1_000L, 3L));

        // Retrying a poison message is pointless: send these straight to the DLT.
        // Deserialization failures (with ErrorHandlingDeserializer) are already classified as
        // not retryable by default; check the Spring for Apache Kafka docs for the current list.
        handler.addNotRetryableExceptions(IllegalArgumentException.class);
        return handler;
    }
}
