package com.acme.invest.i18n;

import com.acme.invest.money.Money;

import java.math.BigDecimal;
import java.text.ChoiceFormat;
import java.text.Collator;
import java.text.MessageFormat;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Run on JDK 21 (CLDR locale data is the default since JDK 9). The outputs are pasted in the README.
 * Non-printing characters are made visible: [NBSP] = U+00A0, [NNBSP] = U+202F, [RLM] = U+200F, [ALM] = U+061C.
 *
 *   javac -d out $(find src/main/java -name '*.java' -path '*money*' -o -name '*.java' -path '*i18n/Locale*' -o -name MoneyFormatter.java)
 *   java -Dstdout.encoding=UTF-8 -cp out com.acme.invest.i18n.LocaleFormattingDemo
 */
public final class LocaleFormattingDemo {

    static final List<Locale> LOCALES = List.of(
            Locale.forLanguageTag("en-US"), Locale.forLanguageTag("en-GB"), Locale.forLanguageTag("de-DE"),
            Locale.forLanguageTag("de-CH"), Locale.forLanguageTag("fr-FR"), Locale.forLanguageTag("es-ES"),
            Locale.forLanguageTag("nl-NL"), Locale.forLanguageTag("ja-JP"), Locale.forLanguageTag("hi-IN"),
            Locale.forLanguageTag("ar-EG"), Locale.forLanguageTag("ar-EG-u-nu-latn"));

    public static void main(String[] args) {
        Money eur = Money.of("1234567.89", "EUR");
        Money jpy = Money.of("1234567", "JPY");
        Money kwd = Money.of("1234.567", "KWD");
        Money usd = Money.of("-1234.50", "USD");

        System.out.println("## Money: same amount, different locales (locale and currency are independent)");
        for (Locale l : LOCALES) {
            System.out.printf("%-16s | %-22s | %-18s | %-16s | %s%n", l.toLanguageTag(),
                    v(MoneyFormatter.format(eur, l)), v(MoneyFormatter.format(jpy, l)),
                    v(MoneyFormatter.format(kwd, l)), v(MoneyFormatter.format(usd, l)));
        }

        System.out.println("\n## Plain numbers and percentages");
        for (Locale l : LOCALES) {
            NumberFormat pct = NumberFormat.getPercentInstance(l);
            pct.setMinimumFractionDigits(2);
            NumberFormat compact = NumberFormat.getCompactNumberInstance(l, NumberFormat.Style.SHORT);
            compact.setMaximumFractionDigits(1); // default is 0, which silently shows 2,500,000 as "2M"
            System.out.printf("%-16s | %-16s | %-10s | %s%n", l.toLanguageTag(),
                    v(NumberFormat.getNumberInstance(l).format(new BigDecimal("1234567.891"))),
                    v(pct.format(0.0725)), v(compact.format(2_500_000)));
        }

        System.out.println("\n## Dates and times: one Instant, shown in the user's zone and locale");
        ZonedDateTime executed = ZonedDateTime.of(2026, 3, 9, 14, 30, 0, 0, ZoneId.of("UTC"));
        for (Locale l : List.of(Locale.forLanguageTag("en-US"), Locale.forLanguageTag("en-GB"),
                Locale.forLanguageTag("de-DE"), Locale.forLanguageTag("es-ES"), Locale.forLanguageTag("ja-JP"))) {
            ZoneId userZone = switch (l.getCountry()) {
                case "US" -> ZoneId.of("America/New_York");
                case "GB" -> ZoneId.of("Europe/London");
                case "JP" -> ZoneId.of("Asia/Tokyo");
                default -> ZoneId.of("Europe/Berlin");
            };
            ZonedDateTime local = executed.withZoneSameInstant(userZone);
            System.out.printf("%-6s %-17s | %-30s | %s%n", l.toLanguageTag(), userZone,
                    v(local.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(l))),
                    v(local.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(l))));
        }

        System.out.println("\n## Parsing is locale-sensitive too: \"1.234\" means different numbers");
        for (String tag : List.of("en-US", "de-DE")) {
            try {
                Number n = NumberFormat.getNumberInstance(Locale.forLanguageTag(tag)).parse("1.234");
                System.out.printf("%-6s parse(\"1.234\") = %s%n", tag, n);
            } catch (java.text.ParseException e) {
                throw new IllegalStateException(e);
            }
        }

        System.out.println("\n## Collation: sorting names");
        List<String> names = List.of("Zoë", "Ångström", "apple", "Österreich", "Zebra", "Örebro", "Äpfel");
        List<String> binary = new ArrayList<>(names);
        binary.sort(null); // String.compareTo: UTF-16 code units, uppercase before lowercase, accents last
        System.out.println("String.compareTo : " + binary);
        for (String tag : List.of("en-GB", "de-DE", "sv-SE")) {
            List<String> sorted = new ArrayList<>(names);
            sorted.sort(Collator.getInstance(Locale.forLanguageTag(tag)));
            System.out.printf("Collator %-7s : %s%n", tag, sorted);
        }

        System.out.println("\n## Pluralisation with the JDK (ChoiceFormat) - fine for en/de/es, wrong for pl/ru/ar");
        MessageFormat mf = new MessageFormat(
                "You have {0,choice,0#no open orders|1#one open order|1<{0,number,integer} open orders}.", Locale.ENGLISH);
        for (int n : new int[]{0, 1, 2, 1500}) {
            System.out.println(mf.format(new Object[]{n}));
        }
        // ChoiceFormat only knows numeric ranges; Polish needs "one / few / many" categories (CLDR plural rules).
        System.out.println("ChoiceFormat pattern check: " + new ChoiceFormat("0#none|1#one|1<many").format(5));

        System.out.println("\n## DST: a local day is not always 24h (Europe/Madrid)");
        ZoneId madrid = ZoneId.of("Europe/Madrid");
        for (LocalDate d : List.of(LocalDate.of(2026, 3, 29), LocalDate.of(2026, 10, 25), LocalDate.of(2026, 6, 1))) {
            Duration len = Duration.between(d.atStartOfDay(madrid), d.plusDays(1).atStartOfDay(madrid));
            System.out.printf("%s : %d hours%n", d, len.toHours());
        }
        System.out.println("02:30 on 2026-03-29 in Madrid does not exist; ZonedDateTime.of shifts it to: "
                + ZonedDateTime.of(LocalDate.of(2026, 3, 29), LocalTime.of(2, 30), madrid));

        System.out.println("\n## DST mismatch: NYSE open (09:30 New York) seen from Madrid");
        ZoneId ny = ZoneId.of("America/New_York");
        for (LocalDate d : List.of(LocalDate.of(2026, 3, 6), LocalDate.of(2026, 3, 9), LocalDate.of(2026, 3, 30))) {
            ZonedDateTime open = ZonedDateTime.of(d, LocalTime.of(9, 30), ny);
            System.out.printf("%s NYSE opens at %s Madrid time%n", d, open.withZoneSameInstant(madrid).toLocalTime());
        }
    }

    /** Make invisible separators visible so the README shows what the bytes really are. */
    static String v(String s) {
        return s.replace(" ", "[NBSP]").replace(" ", "[NNBSP]")
                .replace("‏", "[RLM]").replace("؜", "[ALM]").replace("‎", "[LRM]");
    }

    private LocaleFormattingDemo() {
    }
}
