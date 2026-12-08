package com.acme.invest.calendar;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;

/**
 * "End of day" and "the month of March" are LOCAL concepts. Data is stored as UTC Instants, so a
 * statement period must be translated into a half-open Instant range [start, end) in the account's
 * statement zone (usually the zone of the country where the account is booked, not where the user is today).
 */
public final class StatementPeriods {

    public record InstantRange(Instant startInclusive, Instant endExclusive) {
        public boolean contains(Instant t) {
            return !t.isBefore(startInclusive) && t.isBefore(endExclusive);
        }
        public Duration length() {
            return Duration.between(startInclusive, endExclusive);
        }
    }

    /** atStartOfDay(zone), not atTime(00:00): a few zones have skipped midnight on DST days. */
    public static InstantRange day(LocalDate date, ZoneId zone) {
        return new InstantRange(date.atStartOfDay(zone).toInstant(), date.plusDays(1).atStartOfDay(zone).toInstant());
    }

    public static InstantRange month(YearMonth month, ZoneId zone) {
        return new InstantRange(month.atDay(1).atStartOfDay(zone).toInstant(),
                month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant());
    }

    private StatementPeriods() {
    }
}
