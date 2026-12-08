package com.acme.invest.order.adapter.in.web;

import com.acme.invest.order.application.port.out.DownstreamUnavailableException;
import com.acme.invest.order.domain.exception.OrderDomainException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Translates domain/adapter failures into RFC 9457 problem+json (ProblemDetail, Spring 6+).
 * The mapping "business rule broken -> 422" lives in the web adapter, because only the web
 * adapter knows HTTP exists.
 */
@RestControllerAdvice(assignableTypes = OrderController.class)
class OrderApiExceptionHandler {

    @ExceptionHandler(OrderDomainException.class)
    ProblemDetail onBusinessRule(OrderDomainException ex) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, ex.getMessage());
        problem.setTitle("Order rejected");
        problem.setProperty("code", ex.code());
        return problem;
    }

    @ExceptionHandler(IllegalArgumentException.class) // thrown by value objects (bad ISIN, currency mismatch)
    ProblemDetail onInvalidValue(IllegalArgumentException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(DownstreamUnavailableException.class)
    ProblemDetail onDownstream(DownstreamUnavailableException ex) {
        // 503: the order was NOT placed; the client may retry (with the same Idempotency-Key).
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
    }
}
