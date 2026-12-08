package com.acme.invest.persistence;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.Currency;

/**
 * Stores java.util.Currency as its ISO 4217 alphabetic code ("EUR").
 * Hibernate can already map Currency to VARCHAR on its own; an explicit converter documents the format,
 * works the same on any JPA provider, and is where you would reject non-cash codes like XAU.
 */
@Converter(autoApply = true)
public class CurrencyAttributeConverter implements AttributeConverter<Currency, String> {

    @Override
    public String convertToDatabaseColumn(Currency currency) {
        return currency == null ? null : currency.getCurrencyCode();
    }

    @Override
    public Currency convertToEntityAttribute(String code) {
        return code == null ? null : Currency.getInstance(code.trim()); // trim: CHAR(3) columns may pad
    }
}
