package com.acme.invest.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.boot.autoconfigure.flyway.FlywayDataSource;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;

import javax.sql.DataSource;
import java.time.Clock;

/**
 * Read/write splitting between the Aurora cluster (writer) endpoint and the reader endpoint.
 *
 *   @Transactional                 -> connection from the WRITER pool
 *   @Transactional(readOnly = true) -> connection from the READER pool
 *
 * How it works: LazyConnectionDataSourceProxy hands out a placeholder connection and only
 * fetches a real one at the first statement. By then the transaction manager has already
 * called setReadOnly(true) on it for read-only transactions, so the proxy knows which pool to
 * use (setReadOnlyDataSource exists since Spring Framework 6.1.2). Bonus: transactions that
 * never execute SQL never borrow a connection at all.
 *
 * Before routing anything to readers, accept the consequences:
 *  - Replica lag: a read-only call right after a write may not see that write
 *    (read-your-writes). Anything that feeds a money decision reads from the writer.
 *  - The reader endpoint is DNS-based and balances CONNECTIONS, not queries; a long-lived pool
 *    can stay stuck on one replica. Set maxLifetime so connections rotate.
 *
 * Alternative: the AWS Advanced JDBC Wrapper offers failover-aware drivers and a read/write
 * splitting plugin; evaluate it against this plain-Spring approach (check its current docs).
 */
@Configuration(proxyBeanMethods = false)
public class DataSourceRoutingConfig {

    @Bean
    @FlywayDataSource                                  // migrations always run on the writer
    @ConfigurationProperties("acme.datasource.writer") // binds jdbc-url, username, maximum-pool-size...
    public HikariDataSource writerDataSource() {
        return new HikariDataSource();
    }

    @Bean
    @ConfigurationProperties("acme.datasource.reader")
    public HikariDataSource readerDataSource() {
        var ds = new HikariDataSource();
        ds.setReadOnly(true);   // connections are read-only by default: the proxy won't toggle it
        return ds;
    }

    /** The DataSource everyone (JPA, JdbcClient, transaction manager) actually uses. */
    @Bean
    @Primary
    public DataSource dataSource(HikariDataSource writerDataSource, HikariDataSource readerDataSource) {
        var proxy = new LazyConnectionDataSourceProxy(writerDataSource);
        proxy.setReadOnlyDataSource(readerDataSource);
        return proxy;
    }

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
