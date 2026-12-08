package com.acme.invest.audit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a business operation whose every attempt (success, failure, denial) must leave an audit record.
 * Audit is not debug logging: it answers "who did what, to which object, when, from where, with what result"
 * and is kept for the regulatory retention period, separately from application logs.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Audited {

    /** Stable business action name, e.g. ORDER_PLACE, ORDER_CANCEL, BANK_ACCOUNT_CHANGE. */
    String action();

    /** SpEL over the method parameters that yields the target object id, e.g. "#accountId". */
    String target() default "";
}
