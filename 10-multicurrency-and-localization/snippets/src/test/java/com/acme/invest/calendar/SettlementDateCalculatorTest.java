package com.acme.invest.calendar;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.YearMonth;
import java.util.EnumSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SettlementDateCalculatorTest {

    static final Set<DayOfWeek> SAT_SUN = EnumSet.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY);

    // Test data only: a few 2026 closing days. Production calendars come from a maintained feed.
    static final HolidayCalendar XETRA_HOLIDAYS = HolidayCalendar.of("XETR", SAT_SUN, Set.of(
            LocalDate.of(2026, 4, 3),   // Good Friday
            LocalDate.of(2026, 4, 6),   // Easter Monday
            LocalDate.of(2026, 5, 1)));
    static final HolidayCalendar TARGET2 = HolidayCalendar.of("TARGET2", SAT_SUN, Set.of(
            LocalDate.of(2026, 4, 3), LocalDate.of(2026, 4, 6), LocalDate.of(2026, 5, 1)));
    static final HolidayCalendar NYSE_HOLIDAYS = HolidayCalendar.of("XNYS", SAT_SUN, Set.of(
            LocalDate.of(2026, 4, 3)));  // Good Friday
    static final HolidayCalendar USD_PAYMENTS = HolidayCalendar.of("USD", SAT_SUN, Set.of(
            LocalDate.of(2026, 10, 12))); // Columbus Day: bond/payment holiday while NYSE trades

    static final ExchangeCalendar XETRA = new ExchangeCalendar("XETR", ZoneId.of("Europe/Berlin"),
            LocalTime.of(9, 0), LocalTime.of(17, 30), XETRA_HOLIDAYS);
    static final ExchangeCalendar NYSE = new ExchangeCalendar("XNYS", ZoneId.of("America/New_York"),
            LocalTime.of(9, 30), LocalTime.of(16, 0), NYSE_HOLIDAYS);

    final SettlementDateCalculator calculator = new SettlementDateCalculator();

    @ParameterizedTest(name = "XETRA trade at {0} T+{1} settles {2}")
    @CsvSource({
            "2026-03-31T10:00:00Z, 2, 2026-04-02",  // plain Tue -> Thu
            "2026-04-02T10:00:00Z, 2, 2026-04-08",  // skips Good Friday, weekend, Easter Monday
            "2026-04-02T10:00:00Z, 1, 2026-04-07",
            "2026-04-30T10:00:00Z, 1, 2026-05-04",  // skips 1 May (Fri) and the weekend
            "2026-04-03T10:00:00Z, 0, 2026-04-03"   // T+0 is the trade date by definition
    })
    void xetraSettlement(Instant executedAt, int cycle, LocalDate expected) {
        assertEquals(expected, calculator.settlementDate(executedAt, XETRA, TARGET2, cycle));
    }

    @Test
    void tradeDateIsTheVenueLocalDateNotTheUtcDate() {
        // An extended-hours execution at 22:30 New York on Thursday 5 Nov 2026 = 03:30 UTC on Friday 6 Nov.
        // Trade date is THURSDAY (venue date), so T+1 is Friday 6 Nov. Using the UTC date would give Monday 9 Nov.
        Instant lateThursday = Instant.parse("2026-11-06T03:30:00Z");
        assertEquals(LocalDate.of(2026, 11, 5), NYSE.tradeDate(lateThursday));
        assertEquals(LocalDate.of(2026, 11, 6), calculator.settlementDate(lateThursday, NYSE, USD_PAYMENTS, 1));
    }

    @Test
    void settlementNeedsTheCurrencyCalendarToo() {
        // NYSE is open on Columbus Day, but USD payments are not: T+1 from Friday 9 Oct 2026 skips Mon 12 Oct.
        Instant friday = Instant.parse("2026-10-09T15:00:00Z");
        assertEquals(LocalDate.of(2026, 10, 13), calculator.settlementDate(friday, NYSE, USD_PAYMENTS, 1));
    }

    @Test
    void sessionHoursFollowDstInTheVenueZone() {
        // NYSE opens 09:30 New York = 14:30 UTC in winter, 13:30 UTC once US DST starts (8 March 2026)
        assertEquals(Instant.parse("2026-03-06T14:30:00Z"), NYSE.openingInstant(LocalDate.of(2026, 3, 6)));
        assertEquals(Instant.parse("2026-03-09T13:30:00Z"), NYSE.openingInstant(LocalDate.of(2026, 3, 9)));
        assertTrue(NYSE.isOpen(Instant.parse("2026-03-09T13:45:00Z")));
        assertFalse(NYSE.isOpen(Instant.parse("2026-03-06T13:45:00Z")));
        assertFalse(NYSE.isOpen(Instant.parse("2026-04-03T15:00:00Z"))); // Good Friday
    }

    @Test
    void localDaysAndMonthsAreNotFixedLengthInUtc() {
        ZoneId madrid = ZoneId.of("Europe/Madrid");
        assertEquals(Duration.ofHours(23), StatementPeriods.day(LocalDate.of(2026, 3, 29), madrid).length());
        assertEquals(Duration.ofHours(25), StatementPeriods.day(LocalDate.of(2026, 10, 25), madrid).length());

        StatementPeriods.InstantRange march = StatementPeriods.month(YearMonth.of(2026, 3), madrid);
        assertEquals(Instant.parse("2026-02-28T23:00:00Z"), march.startInclusive()); // CET = UTC+1
        assertEquals(Instant.parse("2026-03-31T22:00:00Z"), march.endExclusive());   // CEST = UTC+2
        // A trade at 22:30 UTC on 31 March is 00:30 on 1 April in Madrid: it belongs to April's statement.
        assertFalse(march.contains(Instant.parse("2026-03-31T22:30:00Z")));
    }
}
