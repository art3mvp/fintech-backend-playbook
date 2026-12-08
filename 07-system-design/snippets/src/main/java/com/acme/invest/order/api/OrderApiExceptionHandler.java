package com.acme.invest.order.api;

import com.acme.invest.order.app.PlaceOrderService.BusinessRejection;
import com.acme.invest.order.app.PlaceOrderService.IdempotencyKeyReusedException;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps domain outcomes to RFC 9457 problem+json responses. */
@RestControllerAdvice
public class OrderApiExceptionHandler {

    @ExceptionHandler(IdempotencyKeyReusedException.class)
    ProblemDetail keyReused(IdempotencyKeyReusedException e) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
        pd.setType(URI.create("https://api.acme-invest.example/problems/idempotency-key-reused"));
        return pd;
    }

    @ExceptionHandler(BusinessRejection.class)
    ProblemDetail rejected(BusinessRejection e) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
        pd.setType(URI.create("https://api.acme-invest.example/problems/" + e.code()));
        pd.setProperty("code", e.code()); // stable machine-readable code for the app (e.g. MARKET_CLOSED)
        return pd;
    }
}
