package com.acme.invest.order.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;
import org.springframework.scheduling.annotation.EnableAsync;

/**
 * @Async runs the method on the auto-configured "applicationTaskExecutor":
 *  - spring.threads.virtual.enabled=true -> SimpleAsyncTaskExecutor on virtual threads (no pool, no queue:
 *    bound concurrency yourself, e.g. Spring 7 @ConcurrencyLimit or a Semaphore, or you can flood a downstream).
 *  - otherwise -> ThreadPoolTaskExecutor (spring.task.execution.pool.*).
 * Boot applies a single TaskDecorator bean to that executor. ContextPropagatingTaskDecorator (Spring 6.1+,
 * needs io.micrometer:context-propagation) copies ThreadLocal context such as the trace context/MDC to the
 * async thread, so logs of the async work keep the same traceId.
 *
 * Caveats of @Async: proxy-based (self-invocation ignored), void methods lose exceptions unless an
 * AsyncUncaughtExceptionHandler is set, and the caller's transaction and SecurityContext do NOT follow.
 */
@Configuration(proxyBeanMethods = false)
@EnableAsync
public class AsyncConfig {

    @Bean
    TaskDecorator contextPropagatingTaskDecorator() {
        return new ContextPropagatingTaskDecorator();
    }
}
