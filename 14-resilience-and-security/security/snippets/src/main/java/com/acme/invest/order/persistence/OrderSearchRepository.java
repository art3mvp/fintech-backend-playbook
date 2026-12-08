package com.acme.invest.order.persistence;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Injection: vulnerable vs fixed, side by side. Keep the vulnerable version only as a teaching aid.
 */
@Repository
public class OrderSearchRepository {

    public record OrderRow(UUID orderId, String isin, String side, String status) { }

    private static final RowMapper<OrderRow> MAPPER = (rs, i) -> new OrderRow(
            rs.getObject("order_id", UUID.class), rs.getString("isin"), rs.getString("side"), rs.getString("status"));

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    public OrderSearchRepository(JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
        this.jdbc = jdbc;
        this.named = named;
    }

    // ---------------------------------------------------------------- VULNERABLE: do not ship
    /**
     * Two injection points:
     *  - isin = "X' OR '1'='1"  -> returns every customer's orders (BOLA via SQLi)
     *  - sort = "created_at; DROP TABLE orders --" or a sub-select for blind extraction
     * Validation in the controller would reduce the risk, but the query itself is still wrong.
     */
    @Deprecated
    public List<OrderRow> searchVulnerable(UUID accountId, String isin, String sort) {
        String sql = "SELECT order_id, isin, side, status FROM orders WHERE account_id = '" + accountId
                + "' AND isin = '" + isin + "' ORDER BY " + sort;
        return jdbc.query(sql, MAPPER);
    }

    // ---------------------------------------------------------------- FIXED
    /**
     * Values are bound as parameters: the driver sends them separately from the SQL text, so they can never
     * change the query's structure.
     *
     * Identifiers (column names in ORDER BY) cannot be bound, so they go through an allowlist that maps
     * API names to SQL fragments we wrote ourselves. The user's string never reaches the SQL text.
     */
    private static final Map<String, String> SORTABLE = Map.of(
            "createdAt", "created_at DESC",
            "isin", "isin ASC",
            "status", "status ASC");

    public List<OrderRow> search(UUID accountId, String isin, String sort, int limit) {
        String orderBy = SORTABLE.get(sort);
        if (orderBy == null) {
            throw new IllegalArgumentException("unsupported sort: " + sort); // 400, and do not echo it into HTML
        }
        var params = new MapSqlParameterSource()
                .addValue("accountId", accountId)
                .addValue("limit", Math.min(limit, 200));
        // Optional filter: append a constant fragment. (":isin IS NULL OR isin = :isin" looks neater but PostgreSQL
        // cannot infer the type of a NULL bind parameter in "IS NULL" and fails at runtime.)
        String isinFilter = "";
        if (isin != null) {
            isinFilter = "AND isin = :isin";
            params.addValue("isin", isin);
        }
        return named.query("""
                SELECT order_id, isin, side, status
                  FROM orders
                 WHERE account_id = :accountId
                   %s
                 ORDER BY %s
                 LIMIT :limit
                """.formatted(isinFilter, orderBy), params, MAPPER); // %s only ever receives our own constants
    }

    /*
     * JPA equivalents:
     *   VULNERABLE: em.createQuery("select o from OrderEntity o where o.isin = '" + isin + "'")   (JPQL injection)
     *   FIXED:      @Query("select o from OrderEntity o where o.accountId = :accountId and o.isin = :isin")
     *               List<OrderEntity> find(@Param("accountId") UUID accountId, @Param("isin") String isin, Sort sort);
     *   Sort from user input: Spring Data validates property names against the entity, but still map API names
     *   explicitly so the API does not leak the schema and cannot sort by sensitive columns.
     */
}
