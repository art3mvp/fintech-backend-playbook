package com.acme.invest.common.correlation;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Puts the correlation id in the MDC for the duration of the request and echoes it back.
 *
 * Runs early so that even logs from security filters carry the id. traceId/spanId are added to
 * the MDC separately by Micrometer Tracing; this filter does not touch them.
 *
 * With virtual threads (spring.threads.virtual.enabled=true) MDC still works: each request runs
 * on its own virtual thread, and MDC is a ThreadLocal on that thread. The finally block matters
 * even more with platform-thread pools, where a leaked MDC value would appear in the NEXT request.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class CorrelationIdFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String correlationId = CorrelationId.sanitizeOrCreate(request.getHeader(CorrelationId.HEADER));
        MDC.put(CorrelationId.MDC_KEY, correlationId);
        // Returned to the caller so support can ask a customer (or the app) for it.
        response.setHeader(CorrelationId.HEADER, correlationId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(CorrelationId.MDC_KEY);
        }
    }
}
