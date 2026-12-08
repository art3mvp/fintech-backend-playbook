package com.acme.invest.calendar;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * A venue's local trading day. Session times are LOCAL wall-clock times in the venue's zone;
 * converting to Instant happens per date, which is what makes DST correct automatically.
 * (Simplified: one continuous session; real venues add auctions, half days and per-segment hours.)
 */
public record ExchangeCalendar(String mic, ZoneId zone, LocalTime open, LocalTime close, HolidayCalendar holidays) {

    /** The trade date is the venue's local date of the execution, NOT the UTC date and NOT the user's date. */
    public LocalDate tradeDate(Instant executedAt) {
        return executedAt.atZone(zone).toLocalDate();
    }

    public boolean isOpen(Instant at) {
        ZonedDateTime local = at.atZone(zone);
        LocalTime t = local.toLocalTime();
        return holidays.isBusinessDay(local.toLocalDate()) && !t.isBefore(open) && t.isBefore(close);
    }

    /** Open instant on a given local date; the UTC offset is resolved for that specific date (DST-aware). */
    public Instant openingInstant(LocalDate date) {
        return ZonedDateTime.of(date, open, zone).toInstant();
    }
}
