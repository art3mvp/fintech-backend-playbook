package com.acme.invest.i18n;

import com.acme.invest.money.Money;

import java.text.NumberFormat;
import java.util.Locale;

/**
 * Formats Money for HUMANS. The locale decides symbols, separators and symbol position; the currency decides
 * which symbol and how many decimals. They are independent: a German user holding USD sees "1.234,56 $".
 *
 * <p>Ideally this runs in the client (web/mobile), which knows the device locale; the API returns
 * {"amount":"1234.56","currency":"USD"}. Server-side formatting is still needed for e-mails, PDFs and push texts.
 */
public final class MoneyFormatter {

    public static String format(Money money, Locale locale) {
        // NumberFormat is mutable and NOT thread-safe: create one per call (cheap) or use a ThreadLocal.
        NumberFormat nf = NumberFormat.getCurrencyInstance(locale);
        nf.setCurrency(money.currency());
        int digits = money.currency().getDefaultFractionDigits(); // JPY 0, KWD 3: do not trust the locale default
        nf.setMinimumFractionDigits(digits);
        nf.setMaximumFractionDigits(digits);
        return nf.format(money.amount());
    }

    private MoneyFormatter() {
    }
}
