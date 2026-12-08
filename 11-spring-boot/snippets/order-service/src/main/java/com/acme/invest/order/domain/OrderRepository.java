package com.acme.invest.order.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    /** Scoping by accountId in the query (not after loading) avoids leaking other accounts' orders. */
    Optional<Order> findByOrderIdAndAccountId(UUID orderId, UUID accountId);

    long countByAccountIdAndStatusIn(UUID accountId, Collection<OrderStatus> statuses);

    /**
     * Bulk update: one SQL statement instead of N entity loads. Trade-off: it bypasses the
     * persistence context, entity callbacks and domain events, and must bump @Version by hand.
     * clearAutomatically avoids stale managed entities after the update.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Order o
               set o.status = com.acme.invest.order.domain.OrderStatus.CANCELLED,
                   o.version = o.version + 1
             where o.type = com.acme.invest.order.domain.OrderType.LIMIT
               and o.status in :statuses
               and o.createdAt < :cutoff
            """)
    int expireLimitOrdersCreatedBefore(Instant cutoff, Collection<OrderStatus> statuses);
}
