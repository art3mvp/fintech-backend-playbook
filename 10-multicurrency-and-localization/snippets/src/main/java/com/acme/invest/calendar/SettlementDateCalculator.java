package com.acme.invest.calendar;

import java.time.Instant;
import java.time.LocalDate;
import java.util.stream.Stream;

/**
 * Computes the intended settlement date: trade date + N business days (T+1, T+2).
 *
 * <p>Rules:
 * <ul>
 *   <li>The trade date is the VENUE's local date (see {@link ExchangeCalendar#tradeDate}).</li>
 *   <li>Counting skips any day that is not a business day in the JOINT calendar
 *       (venue/CSD and the settlement currency's payment system).</li>
 *   <li>The settlement cycle N is market configuration (US moved to T+1 in 2024; the EU targets
 *       11 October 2027), never a constant in code.</li>
 * </ul>
 */
public final class SettlementDateCalculator {

    public LocalDate settlementDate(Instant executedAt, ExchangeCalendar venue, HolidayCalendar currencyCalendar,
                                    int settlementCycleDays) {
        HolidayCalendar joint = HolidayCalendar.joint(venue.holidays(), currencyCalendar);
        return addBusinessDays(venue.tradeDate(executedAt), settlementCycleDays, joint);
    }

    /**
     * Iterates day by day; Stream.iterate + filter + skip reads like the definition
     * ("the Nth business day after the trade date").
     */
    public static LocalDate addBusinessDays(LocalDate start, int businessDays, HolidayCalendar calendar) {
        if (businessDays < 0) throw new IllegalArgumentException("negative offset");
        if (businessDays == 0) return start;
        return Stream.iterate(start.plusDays(1), d -> d.plusDays(1))
                .limit(366) // guard: a calendar with no business days must not loop forever
                .filter(calendar::isBusinessDay)
                .skip(businessDays - 1L)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No business day within a year in " + calendar.id()));
    }
}
