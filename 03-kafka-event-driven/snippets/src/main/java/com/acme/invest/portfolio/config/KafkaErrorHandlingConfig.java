package com.acme.invest.portfolio.config;

import com.acme.invest.common.events.EventEnvelope;
import com.acme.invest.config.TypedListenerFactories;
import com.acme.invest.execution.events.ExecutionReported;
import com.acme.invest.portfolio.messaging.NonRetryableEventException;
import com.fasterxml.jackson.core.type.TypeReference;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.JsonSerializer;
import org.springframework.util.backoff.ExponentialBackOff;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Error handling for portfolio-service listeners: bounded BLOCKING retries, then dead-letter.
 *
 * <p>Why blocking (DefaultErrorHandler) and not @RetryableTopic here? Fills for one account must
 * be applied in order. Non-blocking retry moves the failed record to a retry topic and lets later
 * records of the same partition overtake it; a SELL could be applied before its BUY.
 * Blocking retry keeps order at the cost of stalling the partition while retrying.
 */
@Configuration
public class KafkaErrorHandlingConfig {

    @Bean
    DeadLetterPublishingRecoverer deadLetterRecoverer(KafkaProperties properties,
                                                      ObjectProvider<SslBundles> sslBundles,
                                                      @Value("${spring.kafka.consumer.group-id}") String groupId) {
        var producerProps = properties.buildProducerProperties(sslBundles.getIfAvailable());

        // Records that failed DESERIALISATION are republished with their original raw bytes,
        // records that failed in the listener carry an already-deserialised object. One template each.
        // (Kept as plain objects: declaring KafkaTemplate beans would disable Boot's default one.)
        KafkaOperations<String, byte[]> bytesTemplate = new KafkaTemplate<>(
                new DefaultKafkaProducerFactory<>(producerProps, new StringSerializer(), new ByteArraySerializer()));
        KafkaOperations<String, Object> jsonTemplate = new KafkaTemplate<>(
                new DefaultKafkaProducerFactory<>(producerProps, new StringSerializer(), new JsonSerializer<>()));

        Map<Class<?>, KafkaOperations<?, ?>> templates = new LinkedHashMap<>(); // order matters: most specific first
        templates.put(byte[].class, bytesTemplate);
        templates.put(Object.class, jsonTemplate);

        // DLT per consumer group: the same event can be fine for one service and poison for another.
        // Same partition as the source so per-key order is preserved when the DLT is replayed.
        return new DeadLetterPublishingRecoverer(templates, (record, ex) ->
                new TopicPartition(record.topic() + "." + groupId + ".dlt", record.partition()));
        // The recoverer adds kafka_dlt-* headers: original topic/partition/offset, exception class,
        // message and stack trace. Operators need them to triage and to replay safely.
    }

    @Bean
    DefaultErrorHandler executionsErrorHandler(DeadLetterPublishingRecoverer recoverer) {
        // 4 retries: ~0.5s, 1s, 2s, 4s. Total must stay far below max.poll.interval.ms (5 min),
        // otherwise the consumer is kicked out of the group mid-retry and a rebalance storm follows.
        var backOff = new ExponentialBackOff(500L, 2.0);
        backOff.setMaxInterval(4_000L);
        backOff.setMaxElapsedTime(8_000L);

        var handler = new DefaultErrorHandler(recoverer, backOff);
        // Retrying these is pointless: the same data will fail the same way every time.
        // DeserializationException, MessageConversionException, ConversionException, ClassCastException
        // and a few others are already classified as fatal by the framework.
        handler.addNotRetryableExceptions(
                NonRetryableEventException.class,
                IllegalArgumentException.class,
                DuplicateKeyException.class);   // ledger unique violation = same fill under a new eventId
        // After the recoverer published to the DLT, the handler returns normally and the container
        // commits that record's offset (isAckAfterHandle() defaults to true), so the partition moves on.
        // With AckMode.MANUAL_IMMEDIATE you would also need handler.setCommitRecovered(true).
        return handler;
    }

    @Bean
    ConcurrentKafkaListenerContainerFactory<String, EventEnvelope<ExecutionReported>> executionListenerFactory(
            TypedListenerFactories factories, DefaultErrorHandler executionsErrorHandler) {
        return factories.create(new TypeReference<>() { }, executionsErrorHandler);
    }
}
