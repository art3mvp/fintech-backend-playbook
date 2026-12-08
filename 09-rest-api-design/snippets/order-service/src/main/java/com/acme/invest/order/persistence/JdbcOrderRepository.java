package com.acme.invest.order.persistence;

import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderService.OrderQuery;
import com.acme.invest.order.domain.OrderService.OrderSlice;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.Currency;
import java.util.Optional;
import java.util.UUID;

/**
 * The two queries that matter for the REST examples: keyset pagination and the optimistic-concurrency update.
 */
@Repository
public class JdbcOrderRepository {

    private static final RowMapper<Order> ROW_MAPPER = (rs, n) -> new Order(
            rs.getObject("order_id", UUID.class),
            rs.getString("account_id"),
            rs.getString("isin"),
            Order.Side.valueOf(rs.getString("side")),
            Order.OrderType.valueOf(rs.getString("order_type")),
            rs.getBigDecimal("quantity"),
            rs.getBigDecimal("limit_price") == null ? null
                    : new Money(rs.getBigDecimal("limit_price"), Currency.getInstance(rs.getString("limit_currency"))),
            Order.OrderStatus.valueOf(rs.getString("status")),
            rs.getTimestamp("created_at").toInstant(),
            rs.getLong("version"));

    private final JdbcClient jdbc;

    public JdbcOrderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Order> findById(UUID orderId) {
        return jdbc.sql("SELECT * FROM orders WHERE order_id = :id")
                .param("id", orderId)
                .query(ROW_MAPPER)
                .optional();
    }

    /**
     * Keyset ("seek") pagination, newest first.
     * <p>
     * The row-value comparison (created_at, order_id) < (:c, :i) means "strictly after the last row of the
     * previous page in this sort order". order_id is the tie-breaker: two orders can share a created_at,
     * and without a unique tie-breaker rows would be skipped or duplicated at page boundaries.
     * PostgreSQL can satisfy this with a range scan on orders_account_keyset_idx, so page 10 000 costs the
     * same as page 1. OFFSET would have to read and discard every previous row.
     * <p>
     * We fetch limit + 1 rows: the extra row only tells us whether there is a next page, without a COUNT(*).
     */
    public OrderSlice findPage(OrderQuery q) {
        var sql = new StringBuilder("SELECT * FROM orders WHERE account_id = :accountId");
        if (!q.statuses().isEmpty()) {
            sql.append(" AND status IN (:statuses)");
        }
        if (q.createdAtBefore() != null) {
            sql.append(" AND (created_at, order_id) < (:createdAt, :orderId)");
        }
        sql.append(" ORDER BY created_at DESC, order_id DESC LIMIT :limitPlusOne");

        var stmt = jdbc.sql(sql.toString())
                .param("accountId", q.accountId())
                .param("limitPlusOne", q.limit() + 1);
        if (!q.statuses().isEmpty()) {
            stmt = stmt.param("statuses", q.statuses().stream().map(Enum::name).toList());  // expanded to (?, ?, ...)
        }
        if (q.createdAtBefore() != null) {
            stmt = stmt.param("createdAt", Timestamp.from(q.createdAtBefore()))
                    .param("orderId", q.orderIdBefore());
        }
        var rows = stmt.query(ROW_MAPPER).list();

        boolean hasMore = rows.size() > q.limit();
        return new OrderSlice(hasMore ? rows.subList(0, q.limit()) : rows, hasMore);
    }

    /**
     * Compare-and-set on the version: the WHERE clause is the optimistic lock.
     * Returns the number of updated rows (0 = version mismatch or state no longer cancellable).
     * The caller re-reads the row to tell 412 (version moved) from 409 (state forbids the cancel).
     */
    public int markCancelled(UUID orderId, long expectedVersion) {
        return jdbc.sql("""
                        UPDATE orders
                           SET status = 'CANCELLED', version = version + 1
                         WHERE order_id = :id
                           AND version = :expectedVersion
                           AND status IN ('NEW', 'VALIDATED')
                        """)
                .param("id", orderId)
                .param("expectedVersion", expectedVersion)
                .update();
    }
}
