package com.acme.invest.order.outbox;

import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The relay publishes payloads that are ALREADY JSON strings. Using the default JsonSerializer
 * would serialise the String again (quoted and escaped), so it gets its own String/String template.
 * It reuses all spring.kafka.producer.* settings (acks=all, idempotence, compression...).
 *
 * <p>Note: Boot's auto-configured KafkaTemplate is {@code @ConditionalOnMissingBean}, so declaring
 * this bean switches it off. That is intended in order-service: every event goes through the outbox.
 */
@Configuration
@EnableScheduling
class OutboxRelayConfig {

    @Bean
    KafkaTemplate<String, String> outboxKafkaTemplate(KafkaProperties properties,
                                                      ObjectProvider<SslBundles> sslBundles) {
        var producerFactory = new DefaultKafkaProducerFactory<String, String>(
                properties.buildProducerProperties(sslBundles.getIfAvailable()),
                new StringSerializer(), new StringSerializer());
        return new KafkaTemplate<>(producerFactory);
    }
}
