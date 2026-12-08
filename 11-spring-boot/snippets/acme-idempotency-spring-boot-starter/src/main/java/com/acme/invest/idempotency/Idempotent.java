package com.acme.invest.idempotency;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a Spring MVC handler method as idempotent per client-supplied key (Idempotency-Key header).
 * First call: executes and stores the response. Repeat with the same key and same body: replays the
 * stored response without executing again. Same key with a different body: 409.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)   // RUNTIME: the aspect reads it reflectively at call time
@Documented
public @interface Idempotent {

    /** Header carrying the client-generated key (typically a UUID). */
    String header() default "Idempotency-Key";

    /** If true, a missing header is a 400; if false, the call simply runs without protection. */
    boolean required() default true;

    /** ISO-8601 duration, e.g. "PT24H". Empty = acme.idempotency.default-ttl. */
    String ttl() default "";
}
