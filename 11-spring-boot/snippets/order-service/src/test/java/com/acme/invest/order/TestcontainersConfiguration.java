package com.acme.invest.order;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Containers as Spring BEANS (instead of static @Container fields): their lifecycle follows the
 * application context, so they live as long as the cached context and Spring stops them in the right
 * order. Every integration test that @Imports this class (with the same other settings) reuses ONE
 * context and ONE pair of containers.
 *
 * The same class can power local dev: a TestOrderServiceApplication main method calling
 * SpringApplication.from(OrderServiceApplication::main).with(TestcontainersConfiguration.class).run(args)
 * starts the app against throwaway containers.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgres() {
        return new PostgreSQLContainer<>(DockerImageName.parse("postgres:17-alpine"));
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafka() {
        return new KafkaContainer(DockerImageName.parse("apache/kafka:3.9.0"));
    }
}
