package com.acme.invest.idempotency;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Spring AOP aspect (proxy-based, AspectJ annotation syntax). Applies to beans whose methods carry
 * @Idempotent. Like every Spring AOP advice, it only runs for calls that come through the proxy,
 * which is always true for controller methods invoked by DispatcherServlet.
 *
 * Guarantee and its limit: protects against client retries (timeouts, double clicks). It is not
 * exactly-once: if the process dies after the business commit but before complete(), the key stays
 * IN_PROGRESS until expiry and a retry gets 409 instead of the original response. For the strongest
 * guarantee, also store a client order id with a UNIQUE constraint in the same DB transaction as
 * the order (belt and braces).
 */
@Aspect
public class IdempotencyAspect implements Ordered {

    private static final int MAX_KEY_LENGTH = 100;

    private final IdempotencyStore store;
    private final ObjectMapper mapper;
    private final IdempotencyProperties props;

    public IdempotencyAspect(IdempotencyStore store, ObjectMapper mapper, IdempotencyProperties props) {
        this.store = store;
        this.mapper = mapper;
        this.props = props;
    }

    @Around("@annotation(idempotent)")   // binds the annotation instance to the parameter
    public Object around(ProceedingJoinPoint pjp, Idempotent idempotent) throws Throwable {
        ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.currentRequestAttributes();
        HttpServletRequest request = attrs.getRequest();

        String clientKey = request.getHeader(idempotent.header());
        if (clientKey == null || clientKey.isBlank()) {
            if (idempotent.required()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, idempotent.header() + " header is required");
            }
            return pjp.proceed();
        }
        if (clientKey.length() > MAX_KEY_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, idempotent.header() + " is too long");
        }

        // Scope the key to caller + endpoint: two customers using the same UUID must not collide.
        String principal = request.getUserPrincipal() != null ? request.getUserPrincipal().getName() : "anonymous";
        String scopedKey = sha256(principal + '|' + request.getMethod() + '|' + request.getRequestURI() + '|' + clientKey);
        String fingerprint = sha256(mapper.writeValueAsString(requestBodies(pjp)));
        Duration ttl = idempotent.ttl().isEmpty() ? props.defaultTtl() : Duration.parse(idempotent.ttl());

        return switch (store.acquire(scopedKey, fingerprint, ttl)) {
            case IdempotencyStore.Acquired acquired -> executeAndRecord(pjp, scopedKey);
            case IdempotencyStore.AlreadyCompleted(String json) -> replay(pjp, json, attrs);
            case IdempotencyStore.InProgress inProgress ->
                    throw new IdempotencyConflictException("A request with this key is still being processed");
            case IdempotencyStore.FingerprintMismatch mismatch ->
                    throw new IdempotencyConflictException("This key was already used with a different request");
        };
    }

    private Object executeAndRecord(ProceedingJoinPoint pjp, String scopedKey) throws Throwable {
        Object result;
        try {
            result = pjp.proceed();
        } catch (Throwable t) {
            // The business call failed (and its transaction rolled back): let the client retry with
            // the same key. Trade-off: rejections (4xx) are not cached; a retry re-evaluates them.
            store.release(scopedKey);
            throw t;
        }
        store.complete(scopedKey, mapper.writeValueAsString(result));
        return result;
    }

    private Object replay(ProceedingJoinPoint pjp, String json, ServletRequestAttributes attrs) throws Exception {
        Method method = ((MethodSignature) pjp.getSignature()).getMethod();
        JavaType type = mapper.constructType(method.getGenericReturnType()); // keeps generics, e.g. List<X>
        if (attrs.getResponse() != null) {
            attrs.getResponse().setHeader("Idempotent-Replayed", "true");
        }
        return mapper.readValue(json, type);
    }

    /** Fingerprint only the @RequestBody arguments: other args (principal, request) are not payload. */
    private static List<Object> requestBodies(ProceedingJoinPoint pjp) {
        Method method = ((MethodSignature) pjp.getSignature()).getMethod();
        Annotation[][] parameterAnnotations = method.getParameterAnnotations();
        Object[] args = pjp.getArgs();
        List<Object> bodies = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {           // index-based loop: we need i for two arrays
            for (Annotation a : parameterAnnotations[i]) {
                if (a instanceof RequestBody) {
                    bodies.add(args[i]);
                }
            }
        }
        return bodies;
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    @Override
    public int getOrder() {
        return props.order();
    }
}
