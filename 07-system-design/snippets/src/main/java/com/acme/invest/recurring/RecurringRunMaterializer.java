package com.acme.invest.recurring;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Turns "plan is due" into exactly one plan_runs row per (plan, period), safely, with N instances running.
 *
 * Every instance runs this every few seconds. Correctness does NOT depend on a leader or a
 * distributed lock:
 *  - FOR UPDATE SKIP LOCKED partitions the due plans between instances for the duration of the tx;
 *  - the UNIQUE (plan_id, scheduled_for) constraint makes a duplicate run impossible even if two
 *    instances somehow saw the same plan (e.g. a long GC pause past a lock or statement timeout);
 *  - advancing next_run_at in the same transaction means a crash before commit simply leaves the
 *    plan due, and the next tick (on any instance) retries it.
 *
 * Materialising is cheap and local. The slow, failure-prone work (debit, order placement) is done
 * by separate workers that pick up runs and call out with run_id as the idempotency key.
 */
@Component
public class RecurringRunMaterializer {

    private static final int BATCH = 500;

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final NextRunCalculator calculator;
    private final NextRunCalculator.TradingCalendar tradingCalendar;
    private final InstrumentVenues instrumentVenues;
    private final Clock clock;

    /** Port: primary listing venue (MIC) of an ISIN, from reference data. */
    public interface InstrumentVenues {
        String primaryVenueMic(String isin);
    }

    public RecurringRunMaterializer(JdbcClient jdbc, TransactionTemplate tx, NextRunCalculator calculator,
                                    NextRunCalculator.TradingCalendar tradingCalendar,
                                    InstrumentVenues instrumentVenues, Clock clock) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.calculator = calculator;
        this.tradingCalendar = tradingCalendar;
        this.instrumentVenues = instrumentVenues;
        this.clock = clock;
    }

    record DuePlan(UUID planId, String isin, BigDecimal amount, String currency,
                   NextRunCalculator.Frequency frequency, int anchorDay, ZoneId zone, LocalDate nextRunDate) {}

    @Scheduled(fixedDelayString = "${acme.recurring.materialize-interval:PT5S}")
    public void tick() {
        int processed;
        do {
            // One transaction per batch keeps lock duration and transaction size bounded.
            processed = tx.execute(status -> materializeBatch(clock.instant()));
        } while (processed == BATCH); // drain the backlog (e.g. after an outage) without waiting for the next tick
    }

    private int materializeBatch(Instant now) {
        List<DuePlan> due = jdbc.sql("""
                SELECT plan_id, isin, amount, currency, frequency, anchor_day, time_zone, next_run_date
                FROM recurring_plans
                WHERE status = 'ACTIVE' AND next_run_at <= :now
                ORDER BY next_run_at
                LIMIT :batch
                FOR UPDATE SKIP LOCKED
                """)
                .param("now", Timestamp.from(now))
                .param("batch", BATCH)
                .query((rs, i) -> new DuePlan(
                        rs.getObject("plan_id", UUID.class),
                        rs.getString("isin"),
                        rs.getBigDecimal("amount"),
                        rs.getString("currency"),
                        NextRunCalculator.Frequency.valueOf(rs.getString("frequency")),
                        rs.getInt("anchor_day"),
                        ZoneId.of(rs.getString("time_zone")),
                        rs.getObject("next_run_date", LocalDate.class)))
                .list();

        due.forEach(plan -> materialize(plan, now));
        return due.size();
    }

    private void materialize(DuePlan plan, Instant now) {
        LocalDate tradeDate = calculator.tradeDate(plan.nextRunDate(),
                instrumentVenues.primaryVenueMic(plan.isin()), tradingCalendar);

        // ON CONFLICT DO NOTHING: if this period already has a run, we only need to advance the plan.
        jdbc.sql("""
                INSERT INTO plan_runs (run_id, plan_id, scheduled_for, trade_date, amount, currency,
                                       status, next_attempt_at, created_at, updated_at)
                VALUES (:runId, :planId, :scheduledFor, :tradeDate, :amount, :currency,
                        'SCHEDULED', :now, :now, :now)
                ON CONFLICT (plan_id, scheduled_for) DO NOTHING
                """)
                .param("runId", UUID.randomUUID())
                .param("planId", plan.planId())
                .param("scheduledFor", plan.nextRunDate())
                .param("tradeDate", tradeDate)
                .param("amount", plan.amount())
                .param("currency", plan.currency())
                .param("now", Timestamp.from(now))
                .update();

        LocalDate next = calculator.nextScheduledDate(plan.frequency(), plan.anchorDay(), plan.nextRunDate());
        jdbc.sql("""
                UPDATE recurring_plans
                SET next_run_date = :next, next_run_at = :nextAt, version = version + 1, updated_at = :now
                WHERE plan_id = :planId
                """)
                .param("next", next)
                .param("nextAt", Timestamp.from(calculator.releaseInstant(next, plan.zone())))
                .param("now", Timestamp.from(now))
                .param("planId", plan.planId())
                .update();
    }
}
