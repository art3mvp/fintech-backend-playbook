package com.acme.invest.order.api.error;

import com.acme.invest.order.api.error.ApiExceptions.AccountAccessDeniedException;
import com.acme.invest.order.api.error.ApiExceptions.InvalidPatchException;
import com.acme.invest.order.api.error.ApiExceptions.PreconditionRequiredException;
import com.acme.invest.order.api.http.CursorCodec.InvalidCursorException;
import com.acme.invest.order.client.PricingClient.PricingUnavailableException;
import com.acme.invest.order.api.http.ETags.MalformedETagException;
import com.acme.invest.order.domain.OrderExceptions.BusinessRuleViolationException;
import com.acme.invest.order.domain.OrderExceptions.OrderNotFoundException;
import com.acme.invest.order.domain.OrderExceptions.OrderStateConflictException;
import com.acme.invest.order.domain.OrderExceptions.VersionMismatchException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.Nullable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.net.URI;
import java.util.List;
import java.util.Map;

/**
 * Turns every error into an RFC 9457 Problem Details response (application/problem+json).
 * <p>
 * Extending {@link ResponseEntityExceptionHandler} gives us Problem Details for all built-in Spring MVC
 * exceptions (415, 405, 406, malformed JSON, missing header...) for free; we add the domain ones.
 * Because we declare our own subclass, spring.mvc.problemdetails.enabled is not needed (Boot backs off).
 * <p>
 * Rules followed here:
 * - "type" is a stable URI per error kind: clients switch on it, never on "detail" (human text, may change).
 * - "detail" explains THIS occurrence; never put stack traces, SQL or internal class names in it.
 * - Extension members (errors, code, traceId) are allowed by RFC 9457 and documented in the OpenAPI spec.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);
    static final String TYPE_BASE = "https://api.acme-invest.example/problems/";

    // ---- domain exceptions -------------------------------------------------------------------------

    @ExceptionHandler(OrderNotFoundException.class)
    ProblemDetail notFound(OrderNotFoundException ex, HttpServletRequest req) {
        return problem(HttpStatus.NOT_FOUND, "order-not-found", "Order not found", ex.getMessage(), req);
    }

    @ExceptionHandler(VersionMismatchException.class)
    ProblemDetail versionMismatch(VersionMismatchException ex, HttpServletRequest req) {
        // 412: the client's precondition (If-Match) failed. Client action: GET the order, re-decide, retry.
        return problem(HttpStatus.PRECONDITION_FAILED, "precondition-failed", "Order has changed",
                "The order was modified since you last read it. Fetch it again and retry if still appropriate.", req);
    }

    @ExceptionHandler(PreconditionRequiredException.class)
    ProblemDetail preconditionRequired(PreconditionRequiredException ex, HttpServletRequest req) {
        return problem(HttpStatus.PRECONDITION_REQUIRED, "precondition-required", "If-Match required", ex.getMessage(), req);
    }

    @ExceptionHandler(OrderStateConflictException.class)
    ProblemDetail stateConflict(OrderStateConflictException ex, HttpServletRequest req) {
        // 409: request is fine, but the resource's current state forbids it (e.g. cancel a FILLED order).
        return problem(HttpStatus.CONFLICT, "order-state-conflict", "Order state does not allow this operation",
                ex.getMessage(), req);
    }

    @ExceptionHandler(BusinessRuleViolationException.class)
    ProblemDetail businessRule(BusinessRuleViolationException ex, HttpServletRequest req) {
        // 422: well-formed, valid request refused by a business rule. "code" gives a machine-readable reason.
        var pd = problem(HttpStatus.UNPROCESSABLE_ENTITY, "business-rule-violation", "Order rejected", ex.getMessage(), req);
        pd.setProperty("code", ex.code());   // e.g. INSUFFICIENT_BUYING_POWER, MARKET_CLOSED
        return pd;
    }

    // ---- API-layer exceptions ----------------------------------------------------------------------

    @ExceptionHandler({AccountAccessDeniedException.class, AccessDeniedException.class})
    ProblemDetail forbidden(RuntimeException ex, HttpServletRequest req) {
        // Explicit handler for Spring Security's AccessDeniedException too: otherwise the catch-all below
        // would turn method-security denials into 500s.
        return problem(HttpStatus.FORBIDDEN, "forbidden", "Forbidden", "You are not allowed to perform this operation", req);
    }

    @ExceptionHandler({InvalidCursorException.class, MalformedETagException.class})
    ProblemDetail badRequest(RuntimeException ex, HttpServletRequest req) {
        var slug = ex instanceof InvalidCursorException ? "invalid-cursor" : "invalid-etag";
        return problem(HttpStatus.BAD_REQUEST, slug, "Bad request", ex.getMessage(), req);
    }

    @ExceptionHandler(InvalidPatchException.class)
    ProblemDetail invalidPatch(InvalidPatchException ex, HttpServletRequest req) {
        var status = ex.semantic() ? HttpStatus.UNPROCESSABLE_ENTITY : HttpStatus.BAD_REQUEST;
        var pd = problem(status, "invalid-patch", "Invalid patch document", ex.getMessage(), req);
        pd.setProperty("errors", ex.fieldErrors().stream().map(e -> Map.of("detail", e)).toList());
        return pd;
    }

    /** Domain constructors (Money, Order) reject impossible values with IllegalArgumentException. */
    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail illegalArgument(IllegalArgumentException ex, HttpServletRequest req) {
        return problem(HttpStatus.BAD_REQUEST, "validation-error", "Invalid request", ex.getMessage(), req);
    }

    /** A dependency is down: 503 + Retry-After tells well-behaved clients to back off, and it is not our bug (no 500). */
    @ExceptionHandler(PricingUnavailableException.class)
    ResponseEntity<ProblemDetail> dependencyDown(PricingUnavailableException ex, HttpServletRequest req) {
        var pd = problem(HttpStatus.SERVICE_UNAVAILABLE, "temporarily-unavailable", "Temporarily unavailable",
                "Prices are temporarily unavailable, the order was not placed. Retry with the same Idempotency-Key.", req);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "5")
                .body(pd);
    }

    /** Last line of defence: log with the stack trace, answer with nothing internal. */
    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception ex, HttpServletRequest req) {
        log.error("Unhandled exception on {} {}", req.getMethod(), req.getRequestURI(), ex);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "internal-error", "Internal error",
                "An unexpected error occurred. Quote the traceId when contacting support.", req);
    }

    // ---- built-in Spring MVC exceptions we want to enrich -----------------------------------------

    /** @Valid @RequestBody failures: one entry per field, with a JSON Pointer to the offending property. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex, HttpHeaders headers,
                                                                  HttpStatusCode status, WebRequest request) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "The request body has invalid fields");
        pd.setType(URI.create(TYPE_BASE + "validation-error"));
        pd.setTitle("Invalid request");
        List<Map<String, String>> errors = ex.getBindingResult().getAllErrors().stream()
                .map(err -> Map.of(
                        "pointer", "#/" + (err instanceof FieldError fe ? fe.getField().replace('.', '/') : ""),
                        "detail", String.valueOf(err.getDefaultMessage())))
                .toList();
        pd.setProperty("errors", errors);
        return handleExceptionInternal(ex, pd, headers, HttpStatus.BAD_REQUEST, request);
    }

    /** Constraint violations on @RequestParam / @PathVariable / @RequestHeader (Spring 6.1+ method validation). */
    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException ex,
                                                                            HttpHeaders headers, HttpStatusCode status,
                                                                            WebRequest request) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "One or more parameters are invalid");
        pd.setType(URI.create(TYPE_BASE + "validation-error"));
        pd.setTitle("Invalid request");
        var errors = ex.getParameterValidationResults().stream()          // Spring Framework 6.2+ (Boot 3.4+)
                .flatMap(r -> r.getResolvableErrors().stream()
                        .map(err -> Map.of(
                                "parameter", String.valueOf(r.getMethodParameter().getParameterName()),
                                "detail", String.valueOf(err.getDefaultMessage()))))
                .toList();
        pd.setProperty("errors", errors);
        return handleExceptionInternal(ex, pd, headers, HttpStatus.BAD_REQUEST, request);
    }

    /** Single hook every built-in handler goes through: add instance + traceId consistently. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, @Nullable Object body, HttpHeaders headers,
                                                             HttpStatusCode statusCode, WebRequest request) {
        if (body instanceof ProblemDetail pd && request instanceof ServletWebRequest swr) {
            enrich(pd, swr.getRequest());
        }
        return super.handleExceptionInternal(ex, body, headers, statusCode, request);
    }

    // -------------------------------------------------------------------------------------------------

    private static ProblemDetail problem(HttpStatus status, String slug, String title, String detail,
                                         HttpServletRequest req) {
        var pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setType(URI.create(TYPE_BASE + slug));
        pd.setTitle(title);
        enrich(pd, req);
        return pd;
    }

    private static void enrich(ProblemDetail pd, HttpServletRequest req) {
        // Since Spring Framework 7.1 "instance" is no longer defaulted to the request path, so set it explicitly.
        if (pd.getInstance() == null) {
            pd.setInstance(URI.create(req.getRequestURI()));
        }
        var traceId = MDC.get("traceId");   // populated by Micrometer Tracing when it is on the classpath
        if (traceId != null) {
            pd.setProperty("traceId", traceId);
        }
    }
}
