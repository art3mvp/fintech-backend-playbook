package com.acme.invest.market;

import com.acme.invest.i18n.ApiErrorCode;
import com.acme.invest.market.MarketRulesProperties.CountryConfig;
import com.acme.invest.money.Money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Strategy per market (country of residence of the account). order-service and the deposit flow call
 * {@code registry.forCountry(account.country()).checkOrder(...)} and never branch on the country themselves.
 *
 * <p>Deliberately NOT sealed: onboarding a new country should add a class (or just configuration),
 * not edit this interface. Most countries need only {@link DefaultMarketRules} + YAML; a subclass exists
 * only when a country has behaviour that configuration cannot express (UK ISA allowance tracking).
 */
public interface MarketRules {

    String country();

    CountryConfig config();

    /** Returns ALL violations (not just the first) so the client can show them together. */
    List<Violation> checkOrder(OrderCheck order);

    List<Violation> checkDeposit(DepositCheck deposit);

    record OrderCheck(String accountId, Product product, String isin, BigDecimal quantity, Money estimatedConsideration) {
    }

    record DepositCheck(String accountId, Product wrapper, Money amount, LocalDate bookingDate) {
    }

    /** A code plus named arguments: the web layer localizes it (see LocalizedProblemHandler). */
    record Violation(ApiErrorCode code, Map<String, Object> args) {
    }
}
