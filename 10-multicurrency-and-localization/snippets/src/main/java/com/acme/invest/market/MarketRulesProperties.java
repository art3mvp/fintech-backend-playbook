package com.acme.invest.market;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Typed binding of markets.yaml. Spring Boot binds records through their canonical constructor
 * and converts "GBP" -> Currency, "en-GB" -> Locale, "Europe/London" -> ZoneId out of the box.
 *
 * <p>Country is a first-class dimension: every product decision reads it from here, never from
 * "if (country.equals("GB"))" scattered through services.
 */
@ConfigurationProperties(prefix = "acme.markets")
public record MarketRulesProperties(Map<String, CountryConfig> countries) {

    public MarketRulesProperties {
        countries = Map.copyOf(countries);
    }

    public CountryConfig forCountry(String iso2) {
        CountryConfig config = countries.get(iso2);
        if (config == null) throw new IllegalArgumentException("Country not onboarded: " + iso2);
        return config;
    }

    public record CountryConfig(
            Currency defaultCurrency,
            Locale defaultLocale,          // default for e-mails/PDFs; the user's own choice wins in the app
            ZoneId statementZone,          // "end of day" / "end of month" for statements in this country
            String dataRegion,             // data residency: where this country's PII is stored and processed
            Set<Product> products,
            boolean fractionalShares,
            Set<String> kycDocumentTypes,
            BigDecimal fxMarkupBps,
            Map<String, TaxWrapperConfig> taxWrappers) {

        public CountryConfig {
            products = Set.copyOf(products);
            kycDocumentTypes = Set.copyOf(kycDocumentTypes);
            taxWrappers = taxWrappers == null ? Map.of() : Map.copyOf(taxWrappers);
        }

        public boolean offers(Product product) {
            return products.contains(product);
        }
    }

    /** A tax wrapper's annual subscription limit, in the country's default currency. */
    public record TaxWrapperConfig(BigDecimal annualAllowance, String taxYearStart) {

        public MonthDay taxYearStartDay() {
            return MonthDay.parse("--" + taxYearStart); // "04-06" -> --04-06
        }

        /** First day of the tax year that contains 'date' (UK: 2026-04-05 belongs to the year starting 2025-04-06). */
        public LocalDate taxYearContaining(LocalDate date) {
            LocalDate startThisCalendarYear = taxYearStartDay().atYear(date.getYear());
            return date.isBefore(startThisCalendarYear) ? startThisCalendarYear.minusYears(1) : startThisCalendarYear;
        }
    }
}
