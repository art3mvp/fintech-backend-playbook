package com.acme.invest.market;

import com.acme.invest.i18n.ApiErrorCode;
import com.acme.invest.market.MarketRules.DepositCheck;
import com.acme.invest.market.MarketRules.OrderCheck;
import com.acme.invest.market.MarketRules.Violation;
import com.acme.invest.market.MarketRulesProperties.CountryConfig;
import com.acme.invest.market.MarketRulesProperties.TaxWrapperConfig;
import com.acme.invest.money.Money;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Plain unit tests: the strategies need no Spring context, only the bound configuration records. */
class MarketRulesTest {

    static final CountryConfig GB = new CountryConfig(Currency.getInstance("GBP"), Locale.forLanguageTag("en-GB"),
            ZoneId.of("Europe/London"), "eu-west-2",
            Set.of(Product.STOCKS, Product.ETFS, Product.ISA_STOCKS_AND_SHARES), true,
            Set.of("PASSPORT"), new BigDecimal("15"),
            Map.of("ISA_STOCKS_AND_SHARES", new TaxWrapperConfig(new BigDecimal("20000.00"), "04-06")));
    static final CountryConfig ES = new CountryConfig(Currency.getInstance("EUR"), Locale.forLanguageTag("es-ES"),
            ZoneId.of("Europe/Madrid"), "eu-south-2", Set.of(Product.STOCKS, Product.ETFS), false,
            Set.of("DNI", "NIE", "PASSPORT"), new BigDecimal("20"), Map.of());

    // Fake ledger: 19,500 GBP already subscribed in the 2026/27 tax year
    final UkMarketRules.SubscriptionLedger ledger = (account, wrapper, taxYearStart) ->
            taxYearStart.equals(LocalDate.of(2026, 4, 6)) ? Money.of("19500.00", "GBP") : Money.zero(Currency.getInstance("GBP"));

    final MarketRulesRegistry registry = new MarketRulesRegistry(
            new MarketRulesProperties(Map.of("GB", GB, "ES", ES)), List.of(new UkMarketRules(GB, ledger)));

    @Test
    void registryUsesSpecialisedStrategyWhereOneExistsAndDefaultOtherwise() {
        assertInstanceOf(UkMarketRules.class, registry.forCountry("GB"));
        assertEquals(DefaultMarketRules.class, registry.forCountry("ES").getClass());
        assertThrows(IllegalArgumentException.class, () -> registry.forCountry("UK")); // ISO 3166 is GB
    }

    @ParameterizedTest(name = "{0}: {1} x {2} -> {3} violation(s)")
    @CsvSource({
            "GB, STOCKS,                1.5, 0",
            "ES, STOCKS,                1.5, 1",   // fractional shares disabled in ES
            "ES, STOCKS,                2.000, 0", // 2.000 is a whole number: stripTrailingZeros matters
            "ES, ISA_STOCKS_AND_SHARES, 1,   1",   // UK-only wrapper
            "GB, ETF_SAVINGS_PLAN,      1,   1"
    })
    void productAvailabilityIsConfiguration(String country, Product product, BigDecimal qty, int expectedViolations) {
        MarketRules rules = registry.forCountry(country);
        List<Violation> v = rules.checkOrder(new OrderCheck("acc-1", product, "IE00B4L5Y983", qty,
                Money.of("100.00", rules.config().defaultCurrency().getCurrencyCode())));
        assertEquals(expectedViolations, v.size());
    }

    @Test
    void isaDepositOverTheRemainingAllowanceIsRejectedWithTheRemainingAmount() {
        List<Violation> v = registry.forCountry("GB").checkDeposit(new DepositCheck("acc-1",
                Product.ISA_STOCKS_AND_SHARES, Money.of("600.00", "GBP"), LocalDate.of(2026, 12, 8)));

        assertEquals(1, v.size());
        assertEquals(ApiErrorCode.TAX_WRAPPER_ALLOWANCE_EXCEEDED, v.get(0).code());
        assertEquals(Money.of("500.00", "GBP"), v.get(0).args().get("remaining"));
    }

    @Test
    void depositOnFifthOfAprilBelongsToThePreviousTaxYear() {
        // 5 April 2027 is still in the 2026/27 tax year (19,500 used) -> 600 is too much
        assertEquals(1, registry.forCountry("GB").checkDeposit(new DepositCheck("acc-1",
                Product.ISA_STOCKS_AND_SHARES, Money.of("600.00", "GBP"), LocalDate.of(2027, 4, 5))).size());
        // 6 April 2027 starts a new tax year with a fresh allowance
        assertTrue(registry.forCountry("GB").checkDeposit(new DepositCheck("acc-1",
                Product.ISA_STOCKS_AND_SHARES, Money.of("600.00", "GBP"), LocalDate.of(2027, 4, 6))).isEmpty());
    }

    @Test
    void taxYearBoundaries() {
        TaxWrapperConfig isa = GB.taxWrappers().get("ISA_STOCKS_AND_SHARES");
        assertEquals(LocalDate.of(2025, 4, 6), isa.taxYearContaining(LocalDate.of(2026, 4, 5)));
        assertEquals(LocalDate.of(2026, 4, 6), isa.taxYearContaining(LocalDate.of(2026, 4, 6)));
    }
}
