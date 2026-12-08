package com.acme.invest.portfolio.execution;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.UUID;

@Repository
public class PositionRepository {

    private final JdbcTemplate jdbc;

    public PositionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Atomic upsert: the database adds the delta, so two concurrent fills for the same position
     * cannot overwrite each other (no read-modify-write in Java).
     */
    public void applyFill(UUID accountId, String isin, BigDecimal signedQuantity) {
        jdbc.update("""
                INSERT INTO positions (account_id, isin, quantity, updated_at)
                VALUES (?, ?, ?, now())
                ON CONFLICT (account_id, isin)
                DO UPDATE SET quantity = positions.quantity + EXCLUDED.quantity,
                              updated_at = now()
                """, accountId, isin, signedQuantity);
    }
}
