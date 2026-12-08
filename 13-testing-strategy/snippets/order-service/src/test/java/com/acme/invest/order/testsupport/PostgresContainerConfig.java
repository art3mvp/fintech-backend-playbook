package com.acme.invest.order.testsupport;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One PostgreSQL container per cached Spring context. @ServiceConnection replaces the old
 * @DynamicPropertySource boilerplate: Boot derives the JdbcConnectionDetails from the container.
 *
 * <p>Spring Boot 3.5 / Testcontainers 1.21 package shown. With Boot 4 / Testcontainers 2 the class is
 * org.testcontainers.postgresql.PostgreSQLContainer and the artifact is testcontainers-postgresql.
 */
@TestConfiguration(proxyBeanMethods = false)
public class PostgresContainerConfig {

    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgres() {
        // Pin the same major version as production; "latest" makes builds non-reproducible.
        return new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                // Reuse keeps the container alive between local runs (seconds instead of a cold start).
                // It only takes effect when ~/.testcontainers.properties has testcontainers.reuse.enable=true,
                // so CI (which should start clean) is unaffected.
                .withReuse(true);
    }
}
