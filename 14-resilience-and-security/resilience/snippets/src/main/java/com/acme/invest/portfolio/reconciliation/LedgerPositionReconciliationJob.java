package com.acme.invest.portfolio.reconciliation;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * portfolio-service: proves that the materialised positions table equals what the append-only ledger says.
 *
 * Why it exists: retries, redeliveries, consumer bugs, manual fixes and partial failures all leave tiny drifts
 * that no single request ever sees. In finance the reconciliation job is the safety net that turns
 * "we hope it is consistent" into "we prove it every 15 minutes and page someone when it is not".
 *
 * Ledger    = position_ledger_entries: one immutable row per fill applied (from executions.v1). Source of truth.
 * Projection = positions: current quantity per (account, ISIN), updated in the same transaction as the ledger row.
 *
 * Both tables live in the same database, so one REPEATABLE READ transaction gives a consistent snapshot:
 * there are no "in flight" false positives. Reconciling against an EXTERNAL party (execution-service, the
 * custodian's end-of-day file) has no shared snapshot: there you compare as of a cut-off time and only raise a
 * break if it persists across two runs.
 *
 * The job only DETECTS and RECORDS breaks. It never auto-corrects positions: a wrong "fix" to a customer's
 * holdings is worse than a visible break that an operator investigates.
 */
@Component
public class LedgerPositionReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(LedgerPositionReconciliationJob.class);
    private static final long ADVISORY_LOCK_ID = 0x5245434f4e01L; // arbitrary constant for this job

    private final JdbcTemplate jdbc;
    private final TransactionTemplate snapshotTx;
    private final Clock clock;
    private final AtomicInteger openBreaks; // gauge: alert when > 0

    public LedgerPositionReconciliationJob(JdbcTemplate jdbc, PlatformTransactionManager txManager,
                                           Clock clock, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.snapshotTx = new TransactionTemplate(txManager);
        this.snapshotTx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.openBreaks = meters.gauge("recon.positions.breaks", new AtomicInteger());
    }

    record PositionKey(UUID accountId, String isin) { }

    record Break(PositionKey key, BigDecimal ledgerQty, BigDecimal positionQty) {
        BigDecimal difference() { return positionQty.subtract(ledgerQty); }
    }

    @Scheduled(cron = "0 */15 * * * *")
    public void run() {
        Instant startedAt = clock.instant();
        List<Break> breaks = snapshotTx.execute(status -> {
            // Only one pod runs the job; the lock is released automatically at commit/rollback.
            Boolean locked = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean.class, ADVISORY_LOCK_ID);
            if (!Boolean.TRUE.equals(locked)) {
                return null; // another instance is running it
            }
            List<Break> found = compare(loadLedger(), loadPositions());
            found.forEach(b -> recordBreak(b, startedAt));
            return found;
        });
        if (breaks == null) {
            return;
        }
        openBreaks.set(breaks.size());
        if (breaks.isEmpty()) {
            log.info("position reconciliation clean");
        } else {
            log.error("position reconciliation found {} breaks", breaks.size()); // the gauge drives the page, not this log
        }
    }

    /**
     * Full outer join in memory. Fine for tens of thousands of positions; for millions, page through accounts in
     * key ranges (keyset pagination) or push the comparison into SQL with a FULL OUTER JOIN.
     */
    static List<Break> compare(Map<PositionKey, BigDecimal> ledger, Map<PositionKey, BigDecimal> positions) {
        Set<PositionKey> allKeys = new HashSet<>(ledger.keySet());
        allKeys.addAll(positions.keySet());
        return allKeys.stream()
                .map(k -> new Break(k,
                        ledger.getOrDefault(k, BigDecimal.ZERO),
                        positions.getOrDefault(k, BigDecimal.ZERO)))
                // compareTo, NOT equals: new BigDecimal("10").equals(new BigDecimal("10.000")) is false.
                .filter(b -> b.ledgerQty().compareTo(b.positionQty()) != 0)
                .toList();
    }

    private Map<PositionKey, BigDecimal> loadLedger() {
        return jdbc.query("""
                SELECT account_id, isin,
                       SUM(CASE WHEN side = 'BUY' THEN quantity ELSE -quantity END) AS qty
                  FROM position_ledger_entries
                 GROUP BY account_id, isin
                """, (rs, i) -> Map.entry(
                        new PositionKey(rs.getObject("account_id", UUID.class), rs.getString("isin")),
                        rs.getBigDecimal("qty")))
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private Map<PositionKey, BigDecimal> loadPositions() {
        return jdbc.query("SELECT account_id, isin, quantity FROM positions", (rs, i) -> Map.entry(
                        new PositionKey(rs.getObject("account_id", UUID.class), rs.getString("isin")),
                        rs.getBigDecimal("quantity")))
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private void recordBreak(Break b, Instant runAt) {
        // Upsert so a break that persists across runs is one row with a run counter, not one row per run.
        jdbc.update("""
                INSERT INTO recon_breaks (account_id, isin, ledger_qty, position_qty, first_seen_at, last_seen_at, runs)
                VALUES (?, ?, ?, ?, ?, ?, 1)
                ON CONFLICT (account_id, isin) WHERE resolved_at IS NULL
                DO UPDATE SET ledger_qty = EXCLUDED.ledger_qty, position_qty = EXCLUDED.position_qty,
                              last_seen_at = EXCLUDED.last_seen_at, runs = recon_breaks.runs + 1
                """, b.key().accountId(), b.key().isin(), b.ledgerQty(), b.positionQty(),
                java.sql.Timestamp.from(runAt), java.sql.Timestamp.from(runAt));
    }
}
