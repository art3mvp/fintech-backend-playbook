package com.acme.invest.order.patterns.specification;

/**
 * SPECIFICATION (DDD/Evans-Fowler): a named, composable business predicate. The value is the
 * NAME: "CanTrade = accountActive AND instrumentTradable AND NOT restricted" reads like the
 * rulebook and each part is unit-testable on its own.
 */
@FunctionalInterface
public interface Specification<T> {

    boolean isSatisfiedBy(T candidate);

    default Specification<T> and(Specification<T> other) {
        return c -> isSatisfiedBy(c) && other.isSatisfiedBy(c);
    }

    default Specification<T> or(Specification<T> other) {
        return c -> isSatisfiedBy(c) || other.isSatisfiedBy(c);
    }

    default Specification<T> not() {
        return c -> !isSatisfiedBy(c);
    }
}
