package com.acme.invest.order.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.observation.ObservationPredicate;
import org.springframework.boot.actuate.autoconfigure.metrics.MeterRegistryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;

/**
 * Cross-cutting observability wiring for order-service.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class ObservabilityConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * Copies ThreadLocal context (Observation, trace/span, MDC via context-propagation accessors)
     * from the submitting thread to the worker thread for @Async methods and the auto-configured
     * task executor. Without it, logs from async code lose traceId and spans start new traces.
     */
    @Bean
    ContextPropagatingTaskDecorator contextPropagatingTaskDecorator() {
        return new ContextPropagatingTaskDecorator();
    }

    /**
     * Cardinality guard rails. If a bug ever tags outbound HTTP client metrics with a raw URI
     * (e.g. /quotes/DE0007164600 instead of the template /quotes/{isin}), stop after 100 distinct
     * values instead of creating one time series per ISIN.
     */
    @Bean
    MeterRegistryCustomizer<MeterRegistry> cardinalityGuards() {
        return registry -> registry.config()
                .meterFilter(MeterFilter.maximumAllowableTags("http.client.requests", "uri", 100, MeterFilter.deny()))
                .meterFilter(MeterFilter.maximumAllowableTags("http.server.requests", "uri", 200, MeterFilter.deny()))
                // The "exception" tag holds a class name: bounded, but noisy. Keep it; drop free text elsewhere.
                .meterFilter(MeterFilter.denyNameStartsWith("tomcat.sessions"));   // irrelevant for a stateless API
    }

    /**
     * Do not create metrics or spans for probe and scrape traffic: Kubernetes probes and the
     * Prometheus scraper would otherwise dominate request counts, skew latency percentiles and
     * fill the tracing backend with useless root spans.
     */
    @Bean
    ObservationPredicate ignoreActuatorRequests() {
        return (name, context) -> {
            if (context instanceof ServerRequestObservationContext serverContext) {
                return !serverContext.getCarrier().getRequestURI().startsWith("/actuator");
            }
            return true;
        };
    }
}
