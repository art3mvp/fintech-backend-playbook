package com.acme.invest.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Integration tests run against a REAL PostgreSQL in Docker, with the real Flyway migrations.
 * H2 "in PostgreSQL mode" would not support SKIP LOCKED semantics, partial indexes, JSONB,
 * deferred constraint triggers or MVCC behaviour - exactly the things worth testing here.
 *
 * Pin the image to the same major version as the Aurora cluster. Aurora PostgreSQL is
 * PostgreSQL-compatible, not identical (storage, replication, some parameters), so keep a
 * smoke-test stage against a real Aurora environment too.
 *
 * The container is static: started once per test class (Testcontainers 1.x API, as managed by
 * Spring Boot 3.5; Testcontainers 2.x renamed artifacts/packages - check the migration guide).
 */
@SpringBootTest(properties = {
        "acme.outbox.poller.enabled=false",          // no Kafka in these tests
        "spring.kafka.bootstrap-servers=localhost:9092"
})
@Testcontainers
public abstract class AbstractPostgresIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("acme");

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        // Writer and "reader" both point at the container; routing still goes through the proxy.
        for (var role : new String[] {"writer", "reader"}) {
            registry.add("acme.datasource." + role + ".jdbc-url", POSTGRES::getJdbcUrl);
            registry.add("acme.datasource." + role + ".username", POSTGRES::getUsername);
            registry.add("acme.datasource." + role + ".password", POSTGRES::getPassword);
            registry.add("acme.datasource." + role + ".maximum-pool-size", () -> "12");
        }
    }
}
