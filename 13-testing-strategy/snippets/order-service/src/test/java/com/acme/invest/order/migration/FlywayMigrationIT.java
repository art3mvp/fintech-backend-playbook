package com.acme.invest.order.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Migration tests without Spring: an empty database, Flyway, and SQL. They answer questions the
 * application tests cannot, because those always start from the LATEST schema:
 *   - do all migrations apply in order on an empty database?
 *   - does a data migration (backfill) do the right thing to rows that existed BEFORE it?
 *   - do the constraints we rely on actually exist?
 * A fresh (non-reused) container per class: migration tests must start from nothing.
 * Flyway 10+ needs the org.flywaydb:flyway-database-postgresql module on the classpath.
 */
@Testcontainers
class FlywayMigrationIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private DataSource dataSource;
    private JdbcClient jdbc;

    @BeforeEach
    void cleanDatabase() {
        dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = JdbcClient.create(dataSource);
        flyway(null).clean(); // allowed only because cleanDisabled(false) below; never enable clean in production config
    }

    @Test
    void all_migrations_apply_on_an_empty_database() {
        var result = flyway(null).migrate();

        assertThat(result.success).isTrue();
        assertThat(result.migrationsExecuted).isGreaterThanOrEqualTo(3);
        assertThat(flyway(null).validateWithResult().validationSuccessful).isTrue();
    }

    @Test
    void V2_backfills_time_in_force_for_orders_created_before_it() {
        flyway("1").migrate(); // stop at V1: the schema as the previous release knew it
        jdbc.sql("""
                INSERT INTO orders (order_id, account_id, isin, side, order_type, quantity, status, created_at)
                VALUES ('legacy-1', 'acc-1', 'US0378331005', 'BUY', 'MARKET', 5, 'FILLED', now())
                """).update();

        flyway(null).migrate(); // now apply V2..latest on top of existing data

        var tif = jdbc.sql("SELECT time_in_force FROM orders WHERE order_id = 'legacy-1'").query(String.class).single();
        assertThat(tif).isEqualTo("DAY");
    }

    @Test
    void overfill_is_impossible_at_the_database_level() {
        flyway(null).migrate();

        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO orders (order_id, account_id, isin, side, order_type, quantity, filled_quantity, status, created_at)
                VALUES ('bad-1', 'acc-1', 'US0378331005', 'BUY', 'MARKET', 5, 6, 'FILLED', now())
                """).update())
                .hasMessageContaining("filled_not_above_quantity");
    }

    private Flyway flyway(String target) {
        var config = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .cleanDisabled(false);
        if (target != null) {
            config.target(target);
        }
        return config.load();
    }
}
