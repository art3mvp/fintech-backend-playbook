package com.acme.invest.audit;

import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.MDC;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

/**
 * Writes an AuditEvent for every call to an @Audited method: SUCCESS, FAILURE or DENIED.
 *
 * Ordered with highest precedence so it wraps OUTSIDE the @PreAuthorize interceptor and also records denied
 * attempts (a burst of DENIED on other people's accountIds is exactly the BOLA probing you want to see).
 * Verify the resulting advisor order in your Spring Security version with a test; alternatively publish
 * Spring Security's authorization denied events and audit those.
 */
@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AuditLogAspect {

    private final AuditSink sink;
    private final Clock clock;
    private final SpelExpressionParser parser = new SpelExpressionParser();
    private final DefaultParameterNameDiscoverer parameterNames = new DefaultParameterNameDiscoverer();

    public AuditLogAspect(AuditSink sink, Clock clock) {
        this.sink = sink;
        this.clock = clock;
    }

    @Around("@annotation(audited)")
    public Object audit(ProceedingJoinPoint pjp, Audited audited) throws Throwable {
        String target = resolveTarget(pjp, audited);
        try {
            Object result = pjp.proceed();
            write(audited.action(), target, AuditEvent.Outcome.SUCCESS, null);
            return result;
        } catch (AccessDeniedException e) {
            write(audited.action(), target, AuditEvent.Outcome.DENIED, "access_denied");
            throw e;
        } catch (Throwable e) {
            write(audited.action(), target, AuditEvent.Outcome.FAILURE, e.getClass().getSimpleName()); // no message: may contain PII
            throw e;
        }
    }

    private String resolveTarget(ProceedingJoinPoint pjp, Audited audited) {
        if (audited.target().isBlank()) return null;
        var method = ((MethodSignature) pjp.getSignature()).getMethod();
        var context = new MethodBasedEvaluationContext(pjp.getTarget(), method, pjp.getArgs(), parameterNames);
        Object value = parser.parseExpression(audited.target()).getValue(context);
        return Objects.toString(value, null);
    }

    private void write(String action, String target, AuditEvent.Outcome outcome, String reason) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String actorId = auth == null ? "anonymous" : auth.getName();
        String clientId = auth instanceof JwtAuthenticationToken jwt ? jwt.getToken().getClaimAsString("azp") : null;
        String sourceIp = RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs
                ? clientIp(attrs.getRequest()) : null;

        sink.append(new AuditEvent(UUID.randomUUID(), clock.instant(), "CUSTOMER", actorId, clientId,
                action, target, outcome, reason, MDC.get("traceId"), sourceIp, null));
    }

    /** Trust X-Forwarded-For only because our own load balancer sets it; configure the proxy chain, do not parse blindly. */
    private static String clientIp(HttpServletRequest request) {
        return request.getRemoteAddr(); // with server.forward-headers-strategy=native this is the real client IP
    }
}
