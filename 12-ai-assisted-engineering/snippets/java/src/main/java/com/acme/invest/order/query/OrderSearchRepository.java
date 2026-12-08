package com.acme.invest.order.query;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Corrected version of AI example #4 (see verification.md).
 *
 * Values are bound as parameters (never concatenated). Identifiers such as the ORDER BY column
 * cannot be bound as parameters, so they come from a fixed allow-list keyed by an API enum.
 * accountId always comes from the authenticated principal, never from the request body.
 */
@Repository
public class OrderSearchRepository {

    public enum SortField { CREATED_AT, STATUS, ISIN }

    // API value -> trusted SQL fragment. Anything else is impossible by construction.
    private static final Map<SortField, String> SORT_COLUMNS = Map.of(
            SortField.CREATED_AT, "created_at",
            SortField.STATUS, "status",
            SortField.ISIN, "isin");

    private static final int MAX_PAGE_SIZE = 200;

    private final NamedParameterJdbcTemplate jdbc;

    public OrderSearchRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record OrderRow(UUID orderId, String isin, String side, String status,
                           BigDecimal quantity, BigDecimal limitPrice, Instant createdAt) { }

    public List<OrderRow> search(UUID authenticatedAccountId, String isinOrNull, String statusOrNull,
                                 SortField sort, boolean descending, int pageSize) {
        var sql = new StringBuilder("""
                SELECT order_id, isin, side, status, quantity, limit_price, created_at
                  FROM orders
                 WHERE account_id = :accountId
                """);
        var params = new MapSqlParameterSource("accountId", authenticatedAccountId);

        if (isinOrNull != null) {
            sql.append(" AND isin = :isin");
            params.addValue("isin", isinOrNull);
        }
        if (statusOrNull != null) {
            sql.append(" AND status = :status");
            params.addValue("status", statusOrNull);
        }
        // Only trusted constants are appended to the SQL text
        sql.append(" ORDER BY ").append(SORT_COLUMNS.get(sort)).append(descending ? " DESC" : " ASC");
        sql.append(" LIMIT :limit");
        params.addValue("limit", Math.min(Math.max(pageSize, 1), MAX_PAGE_SIZE)); // bounded page

        return jdbc.query(sql.toString(), params, ROW_MAPPER);
    }

    private static final RowMapper<OrderRow> ROW_MAPPER = (rs, rowNum) -> new OrderRow(
            rs.getObject("order_id", UUID.class),
            rs.getString("isin"),
            rs.getString("side"),
            rs.getString("status"),
            rs.getBigDecimal("quantity"),
            rs.getBigDecimal("limit_price"),
            rs.getTimestamp("created_at").toInstant());
}
