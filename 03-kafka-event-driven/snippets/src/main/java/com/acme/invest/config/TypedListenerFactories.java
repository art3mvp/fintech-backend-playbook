package com.acme.invest.config;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.kafka.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JsonDeserializer;
import org.springframework.stereotype.Component;

/**
 * Builds listener container factories whose value deserializer targets one concrete type, e.g.
 * {@code EventEnvelope<ExecutionReported>}. Generic envelopes cannot be described by a class name
 * in application.yml, so we build them in code from a Jackson {@link TypeReference}.
 *
 * <p>All the Boot "spring.kafka.consumer.*" and "spring.kafka.listener.*" settings still apply
 * (ack-mode, concurrency, isolation level, ...) because we reuse Boot's properties and configurer.
 */
@Component
public class TypedListenerFactories {

    private final KafkaProperties kafkaProperties;
    private final ObjectProvider<SslBundles> sslBundles;
    private final ConcurrentKafkaListenerContainerFactoryConfigurer configurer;
    private final ObjectMapper objectMapper;

    public TypedListenerFactories(KafkaProperties kafkaProperties, ObjectProvider<SslBundles> sslBundles,
                                  ConcurrentKafkaListenerContainerFactoryConfigurer configurer,
                                  ObjectMapper objectMapper) {
        this.kafkaProperties = kafkaProperties;
        this.sslBundles = sslBundles;
        this.configurer = configurer;
        this.objectMapper = objectMapper;
    }

    public <T> ConcurrentKafkaListenerContainerFactory<String, T> create(TypeReference<T> valueType,
                                                                          CommonErrorHandler errorHandler) {
        var json = new JsonDeserializer<T>(valueType, objectMapper, false); // false: ignore type headers
        // Wrap so that bad bytes become a DeserializationException routed by the error handler.
        var valueDeserializer = new ErrorHandlingDeserializer<>(json);

        var consumerFactory = new DefaultKafkaConsumerFactory<>(
                kafkaProperties.buildConsumerProperties(sslBundles.getIfAvailable()),
                new ErrorHandlingDeserializer<>(new StringDeserializer()),
                valueDeserializer);

        var factory = new ConcurrentKafkaListenerContainerFactory<String, T>();
        // Unchecked cast is safe: the configurer only reads listener properties from Boot.
        @SuppressWarnings({"unchecked", "rawtypes"})
        var raw = (ConcurrentKafkaListenerContainerFactory) factory;
        configurer.configure(raw, (DefaultKafkaConsumerFactory) consumerFactory);
        if (errorHandler != null) {            // null = keep the framework default (or let @RetryableTopic decide)
            factory.setCommonErrorHandler(errorHandler);
        }
        return factory;
    }
}
