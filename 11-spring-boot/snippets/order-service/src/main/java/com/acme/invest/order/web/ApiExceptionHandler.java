package com.acme.invest.order.web;

import com.acme.invest.idempotency.IdempotencyConflictException;
import com.acme.invest.order.app.OrderNotFoundException;
import com.acme.invest.order.app.OrderRejectedException;
import com.acme.invest.order.pricing.PricingUnavailableException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.net.URI;
import java.util.List;
import java.util.Map;

/**
 * RFC 9457 (formerly 7807) Problem Details, Content-Type application/problem+json.
 * Extending ResponseEntityExceptionHandler gives ProblemDetail bodies for all Spring MVC exceptions
 * (400 binding errors, 405, 415, ...). Without extending it, set spring.mvc.problemdetails.enabled=true.
 *
 * Deliberately NO @ExceptionHandler(Exception.class): a catch-all would also swallow
 * AccessDeniedException thrown by @PreAuthorize, turning a 403 into a 500. Unknown exceptions fall
 * through to Boot's error handling, which logs them and returns a generic 500 without stack traces.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final String TYPE_BASE = "https://api.acme-invest.example/problems/";

    @ExceptionHandler(OrderNotFoundException.class)
    ProblemDetail notFound(OrderNotFoundException ex) {
        return problem(HttpStatus.NOT_FOUND, "order-not-found", "Order not found", ex.getMessage());
    }

    @ExceptionHandler(OrderRejectedException.class)
    ProblemDetail rejected(OrderRejectedException ex) {
        var pd = problem(HttpStatus.UNPROCESSABLE_ENTITY, "order-rejected", "Order rejected", ex.getMessage());
        pd.setProperty("reasonCode", ex.reasonCode());   // stable code clients can switch on
        return pd;
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    ProblemDetail concurrentUpdate(ObjectOptimisticLockingFailureException ex) {
        return problem(HttpStatus.CONFLICT, "concurrent-update", "Concurrent update",
                "The order changed while processing the request; reload and retry");
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    ProblemDetail idempotencyConflict(IdempotencyConflictException ex) {
        return problem(HttpStatus.CONFLICT, "idempotency-conflict", "Idempotency conflict", ex.getMessage());
    }

    @ExceptionHandler(PricingUnavailableException.class)
    ResponseEntity<ProblemDetail> pricingDown(PricingUnavailableException ex) {
        var pd = problem(HttpStatus.SERVICE_UNAVAILABLE, "pricing-unavailable", "Pricing unavailable",
                "Orders cannot be validated right now");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "5")
                .body(pd);
    }

    /** Enrich the default 400 ProblemDetail with per-field errors. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
                                                                  HttpHeaders headers, HttpStatusCode status,
                                                                  WebRequest request) {
        ProblemDetail pd = ex.getBody();
        pd.setType(URI.create(TYPE_BASE + "validation-failed"));
        List<Map<String, String>> errors = ex.getBindingResult().getAllErrors().stream()
                .map(error -> Map.of(
                        "field", error instanceof org.springframework.validation.FieldError fe ? fe.getField() : error.getObjectName(),
                        "message", String.valueOf(error.getDefaultMessage())))
                .toList();
        pd.setProperty("errors", errors);
        return handleExceptionInternal(ex, pd, headers, status, request);
    }

    private static ProblemDetail problem(HttpStatus status, String type, String title, String detail) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setType(URI.create(TYPE_BASE + type));
        pd.setTitle(title);
        return pd;
    }
}
