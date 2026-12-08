package com.acme.invest.persistence;

import com.acme.invest.money.Money;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.math.BigDecimal;
import java.util.Currency;

/**
 * JPA mapping for Money as TWO columns (amount NUMERIC + currency CHAR(3)).
 *
 * <p>Why a separate embeddable instead of annotating the domain record?
 * The domain Money normalises scale and validates; the DB column has ONE fixed scale (4 here) for all
 * currencies. Keeping the mapping type separate lets the domain stay free of JPA and makes the
 * scale conversion explicit in {@link #toMoney()}. Hibernate 6.2+ can map records as embeddables.
 *
 * <p>Use it in an entity with column-name overrides when an entity has several amounts:
 * <pre>{@code
 * @Embedded
 * @AttributeOverride(name = "amount",   column = @Column(name = "gross_amount"))
 * @AttributeOverride(name = "currency", column = @Column(name = "gross_currency"))
 * private MoneyEmbeddable gross;
 * }</pre>
 */
@Embeddable
public record MoneyEmbeddable(
        @Column(name = "amount", precision = 19, scale = 4, nullable = false) BigDecimal amount,
        @Column(name = "currency", length = 3, nullable = false) Currency currency) { // see CurrencyAttributeConverter

    public static MoneyEmbeddable from(Money money) {
        return new MoneyEmbeddable(money.amount(), money.currency());
    }

    /** The DB returns scale 4 ("10.5000"); Money's constructor normalises back to the currency's minor units
     *  and throws if the stored value has more decimals than the currency allows (data corruption = loud). */
    public Money toMoney() {
        return new Money(amount, currency);
    }
}
