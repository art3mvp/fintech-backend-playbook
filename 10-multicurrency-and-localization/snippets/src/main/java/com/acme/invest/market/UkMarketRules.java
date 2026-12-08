package com.acme.invest.market;

import com.acme.invest.i18n.ApiErrorCode;
import com.acme.invest.market.MarketRulesProperties.CountryConfig;
import com.acme.invest.market.MarketRulesProperties.TaxWrapperConfig;
import com.acme.invest.money.Money;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * UK specifics that configuration alone cannot express: an ISA has an annual SUBSCRIPTION allowance per
 * tax year (6 April to 5 April), so a deposit must be checked against what was already subscribed this
 * tax year. The allowance VALUE stays in configuration because governments change it; the RULE lives here.
 * (Simplified: real ISA rules also cover multiple ISA types sharing one allowance, transfers, and
 * withdrawals that may or may not restore allowance depending on the product's terms.)
 */
public class UkMarketRules extends DefaultMarketRules {

    /** Port to the ledger: total subscribed into this wrapper since the start of the given tax year. */
    public interface SubscriptionLedger {
        Money subscribedSince(String accountId, Product wrapper, LocalDate taxYearStart);
    }

    private final SubscriptionLedger ledger;

    public UkMarketRules(CountryConfig config, SubscriptionLedger ledger) {
        super("GB", config);
        this.ledger = ledger;
    }

    @Override
    public List<Violation> checkDeposit(DepositCheck deposit) {
        List<Violation> violations = new ArrayList<>(super.checkDeposit(deposit));
        TaxWrapperConfig wrapper = config().taxWrappers().get(deposit.wrapper().name());
        if (wrapper == null || !violations.isEmpty()) {
            return violations; // not a tax wrapper, or already rejected
        }
        // The booking date must be the UK local date (statementZone), not the UTC date: a deposit at
        // 00:30 BST on 6 April is in the NEW tax year even though it is still 5 April in UTC.
        LocalDate taxYearStart = wrapper.taxYearContaining(deposit.bookingDate());
        Money allowance = Money.of(wrapper.annualAllowance(), config().defaultCurrency());
        Money used = ledger.subscribedSince(deposit.accountId(), deposit.wrapper(), taxYearStart);
        Money remaining = allowance.minus(used);
        if (deposit.amount().isGreaterThan(remaining)) {
            Map<String, Object> args = new LinkedHashMap<>(); // ordered: {0} wrapper, {1} remaining
            args.put("wrapper", "ISA");
            args.put("remaining", remaining.isNegative() ? Money.zero(remaining.currency()) : remaining);
            violations.add(new Violation(ApiErrorCode.TAX_WRAPPER_ALLOWANCE_EXCEEDED, args));
        }
        return violations;
    }
}
