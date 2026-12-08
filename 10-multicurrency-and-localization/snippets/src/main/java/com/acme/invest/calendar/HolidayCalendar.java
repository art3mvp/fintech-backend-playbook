package com.acme.invest.calendar;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;

/**
 * A business-day calendar: which LOCAL dates are working days for a market or a currency.
 *
 * <p>Holidays are data, not code: load them from a maintained source (exchange notices, a vendor feed)
 * into a table, refresh yearly, and alert when a calendar has no entries for next year.
 * Weekends are configurable because not every market rests on Saturday/Sunday.
 */
public interface HolidayCalendar {

    String id();

    boolean isBusinessDay(LocalDate date);

    static HolidayCalendar of(String id, Set<DayOfWeek> weekend, Set<LocalDate> holidays) {
        Set<DayOfWeek> weekendCopy = weekend.isEmpty() ? EnumSet.noneOf(DayOfWeek.class) : EnumSet.copyOf(weekend);
        Set<LocalDate> holidayCopy = Set.copyOf(holidays);
        return new HolidayCalendar() {
            @Override public String id() { return id; }
            @Override public boolean isBusinessDay(LocalDate d) {
                return !weekendCopy.contains(d.getDayOfWeek()) && !holidayCopy.contains(d);
            }
        };
    }

    /** Settlement needs BOTH the market and the currency's payment system open: intersect calendars. */
    static HolidayCalendar joint(HolidayCalendar... calendars) {
        String id = String.join("+", Arrays.stream(calendars).map(HolidayCalendar::id).toList());
        return new HolidayCalendar() {
            @Override public String id() { return id; }
            @Override public boolean isBusinessDay(LocalDate d) {
                return Arrays.stream(calendars).allMatch(c -> c.isBusinessDay(d));
            }
        };
    }
}
