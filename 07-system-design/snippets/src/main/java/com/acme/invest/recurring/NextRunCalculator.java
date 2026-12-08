package com.acme.invest.recurring;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.Objects;

/**
 * Pure date logic for recurring plans. No I/O, so it is unit-testable for every nasty calendar case:
 * the 31st in February, DST switches, weekends and exchange holidays.
 *
 * Two different questions, deliberately separated:
 *  1. "Which period is due?" -> {@link #nextScheduledDate}: the customer's LOCAL calendar date.
 *     This is the identity of a run (plan_runs.scheduled_for) and never moves because of holidays,
 *     otherwise a holiday shift could make two periods collapse into one date or skip one.
 *  2. "When do we actually trade?" -> {@link #tradeDate}: first trading day >= scheduled date
 *     on the instrument's venue. This is a property of the run, not of the schedule.
 */
public final class NextRunCalculator {

    public enum Frequency { WEEKLY, BIWEEKLY, MONTHLY }

    /** Port: which days does this venue trade? Backed by a reference-data table, refreshed yearly. */
    public interface TradingCalendar {
        boolean isTradingDay(String venueMic, LocalDate date);
    }

    /** Local time of day at which a due plan becomes eligible (before the batch cut-off). */
    private final LocalTime releaseTime;

    public NextRunCalculator(LocalTime releaseTime) {
        this.releaseTime = Objects.requireNonNull(releaseTime);
    }

    /**
     * @param previous  the scheduled_for of the run that was just materialised
     * @param anchorDay ISO day-of-week (1-7) for WEEKLY/BIWEEKLY, day-of-month (1-31) for MONTHLY
     */
    public LocalDate nextScheduledDate(Frequency frequency, int anchorDay, LocalDate previous) {
        return switch (frequency) {
            case WEEKLY -> previous.with(TemporalAdjusters.next(DayOfWeek.of(anchorDay)));
            case BIWEEKLY -> previous.with(TemporalAdjusters.next(DayOfWeek.of(anchorDay))).plusWeeks(1);
            case MONTHLY -> {
                // Anchor 31 in a 30-day month (or 29-31 in February) clamps to the month's last day.
                // Computing from the ANCHOR, not from `previous`, avoids drift: 31 Jan -> 28 Feb -> 31 Mar
                // (and not 28 Mar, which is what previous.plusMonths(1) would give after February).
                YearMonth nextMonth = YearMonth.from(previous).plusMonths(1);
                yield nextMonth.atDay(Math.min(anchorDay, nextMonth.lengthOfMonth()));
            }
        };
    }

    /**
     * The instant the scheduler polls on. Computed from LOCAL date + LOCAL time + zone, so a plan
     * "every 1st at 06:00 Madrid time" stays at 06:00 local across DST changes.
     * If 06:00 does not exist that day (DST gap), atZone() shifts it forward by the gap length,
     * which is the behaviour we want.
     */
    public Instant releaseInstant(LocalDate scheduledFor, ZoneId customerZone) {
        return scheduledFor.atTime(releaseTime).atZone(customerZone).toInstant();
    }

    /** First trading day on or after the scheduled date. Bounded loop: no calendar has 15 closed days in a row. */
    public LocalDate tradeDate(LocalDate scheduledFor, String venueMic, TradingCalendar calendar) {
        LocalDate d = scheduledFor;
        for (int i = 0; i < 15; i++) {           // a loop is clearer than a Stream.iterate+filter+findFirst here
            if (calendar.isTradingDay(venueMic, d)) {
                return d;
            }
            d = d.plusDays(1);
        }
        throw new IllegalStateException("no trading day within 15 days of " + scheduledFor + " on " + venueMic);
    }
}
