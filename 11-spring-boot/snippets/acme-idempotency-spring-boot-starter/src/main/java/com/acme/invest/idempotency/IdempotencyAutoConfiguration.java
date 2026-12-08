package com.acme.invest.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcClientAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Clock;

/**
 * Auto-configuration for @Idempotent. Registered in
 * META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports (NOT component-scanned:
 * auto-configurations must never be picked up by an application's @ComponentScan).
 *
 * Rules followed:
 *  - @AutoConfiguration(after = ...) so @ConditionalOnBean sees JdbcClient/ObjectMapper: bean conditions
 *    only see beans DEFINED so far, which is why they are only reliable inside ordered auto-configurations.
 *  - Every bean is @ConditionalOnMissingBean: the application always wins (back-off principle).
 *  - @ConditionalOnClass guards optional dependencies so the app does not fail if they are absent.
 *  - proxyBeanMethods = false (the @AutoConfiguration default): no CGLIB subclass, faster startup.
 *
 * Boot 4 note: auto-configuration classes moved to per-technology modules/packages (e.g. the JDBC and
 * Jackson ones); update the `after` references when upgrading.
 */
@AutoConfiguration(after = {JdbcClientAutoConfiguration.class, JacksonAutoConfiguration.class})
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass({Aspect.class, JdbcClient.class, ObjectMapper.class})
@ConditionalOnProperty(prefix = "acme.idempotency", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(IdempotencyProperties.class)
public class IdempotencyAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(JdbcClient.class)
    IdempotencyStore idempotencyStore(JdbcClient jdbcClient, IdempotencyProperties props) {
        return new JdbcIdempotencyStore(jdbcClient, props.tableName(), Clock.systemUTC());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean({IdempotencyStore.class, ObjectMapper.class})
    IdempotencyAspect idempotencyAspect(IdempotencyStore store, ObjectMapper mapper, IdempotencyProperties props) {
        return new IdempotencyAspect(store, mapper, props);
    }
}
