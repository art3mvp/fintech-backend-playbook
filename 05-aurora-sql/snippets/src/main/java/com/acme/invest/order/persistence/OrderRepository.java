package com.acme.invest.order.persistence;

import com.acme.invest.order.domain.OrderEntity;
import com.acme.invest.order.domain.OrderStatus;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<OrderEntity, UUID> {

    /**
     * Pessimistic lock: SELECT ... FOR UPDATE (PostgreSQL row lock, held until commit/rollback).
     * Use it when a conflict is LIKELY and retrying is expensive or not possible, e.g. the
     * execution-service applying fills and a user cancel racing on the same order.
     * Must be called inside a @Transactional method, otherwise the lock is released immediately
     * (and Spring Data throws, because a lock requires an active transaction).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from OrderEntity o where o.orderId = :orderId")
    Optional<OrderEntity> findByIdForUpdate(@Param("orderId") UUID orderId);

    /**
     * Same lock but fail fast (FOR UPDATE NOWAIT): a lock timeout of 0 means "do not wait".
     * Good for user-facing calls: answer 409 "order is being processed" instead of queueing.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "0"))
    @Query("select o from OrderEntity o where o.orderId = :orderId")
    Optional<OrderEntity> findByIdForUpdateNoWait(@Param("orderId") UUID orderId);

    /** Page 1 of "my orders, newest first". Served by ix_orders_account_created. */
    @Query(value = """
            SELECT * FROM orders
            WHERE account_id = :accountId
            ORDER BY created_at DESC, order_id DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<OrderEntity> findFirstPage(@Param("accountId") UUID accountId, @Param("limit") int limit);

    /**
     * Next pages with keyset (seek) pagination. The cursor is the (created_at, order_id) of the
     * last row the client saw; order_id breaks ties so the ordering is total and no row is
     * skipped or duplicated. Native SQL because the row-value comparison
     * (created_at, order_id) < (?, ?) maps 1:1 onto the composite index range scan.
     * Cost per page is constant, unlike OFFSET, whose cost grows with the page number.
     */
    @Query(value = """
            SELECT * FROM orders
            WHERE account_id = :accountId
              AND (created_at, order_id) < (:createdAt, :orderId)
            ORDER BY created_at DESC, order_id DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<OrderEntity> findPageAfter(@Param("accountId") UUID accountId,
                                    @Param("createdAt") Instant createdAt,
                                    @Param("orderId") UUID orderId,
                                    @Param("limit") int limit);

    /**
     * Read-model projection: list screens do not need managed entities (no dirty checking,
     * no persistence-context memory, only the columns needed). Interface/record projections
     * are the cheapest way to read with Spring Data JPA.
     */
    @Query("""
            select new com.acme.invest.order.persistence.OrderSummary(
                   o.orderId, o.instrumentId, o.side, o.quantity, o.filledQuantity, o.status, o.createdAt)
            from OrderEntity o
            where o.accountId = :accountId and o.status in :statuses
            order by o.createdAt desc
            """)
    List<OrderSummary> findSummaries(@Param("accountId") UUID accountId, @Param("statuses") Collection<OrderStatus> statuses);
}
