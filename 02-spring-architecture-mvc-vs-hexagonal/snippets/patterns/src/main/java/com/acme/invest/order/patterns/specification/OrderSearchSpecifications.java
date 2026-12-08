package com.acme.invest.order.patterns.specification;

import com.acme.invest.order.entity.OrderEntity;
import com.acme.invest.order.entity.OrderEntity.OrderStatus;
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;
import java.util.Collection;

/**
 * Spring Data JPA's Specification (a different interface with the same idea): composable
 * WHERE-clause fragments for dynamic search screens ("my orders, filtered by status and date"),
 * instead of an explosion of findByAccountIdAndStatusAndCreatedAtBetween... methods.
 * Written against the layered OrderEntity; in hexagonal it lives inside the persistence adapter.
 * Repository must extend JpaSpecificationExecutor<OrderEntity>.
 */
public final class OrderSearchSpecifications {

    private OrderSearchSpecifications() {
    }

    public static Specification<OrderEntity> forAccount(String accountId) {
        return (root, query, cb) -> cb.equal(root.get("accountId"), accountId);
    }

    public static Specification<OrderEntity> statusIn(Collection<OrderStatus> statuses) {
        return (root, query, cb) -> root.get("status").in(statuses);
    }

    public static Specification<OrderEntity> createdBetween(Instant from, Instant to) {
        return (root, query, cb) -> cb.between(root.get("createdAt"), from, to);
    }

    /** Usage: repo.findAll(openOrders("ACC-1", from, to), PageRequest.of(0, 50, Sort.by("createdAt").descending())) */
    public static Specification<OrderEntity> openOrders(String accountId, Instant from, Instant to) {
        return forAccount(accountId)
                .and(statusIn(java.util.List.of(OrderStatus.NEW, OrderStatus.VALIDATED,
                        OrderStatus.ROUTED, OrderStatus.PARTIALLY_FILLED)))
                .and(createdBetween(from, to));
    }
}
