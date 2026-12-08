package com.acme.invest.json;

import com.acme.invest.money.Money;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import org.springframework.boot.jackson.JsonComponent;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Currency;

/**
 * Wire format for Money in REST and in JSON events:
 * <pre>{"amount":"1234.50","currency":"EUR"}</pre>
 *
 * <p>Amount is a JSON STRING, not a JSON number, because many consumers (JavaScript, some JSON libraries)
 * parse numbers into IEEE-754 doubles, which cannot represent 0.1 exactly and lose integer precision
 * above 2^53. A string survives every hop unchanged; the client parses it with a decimal library.
 * The scale always matches the currency (JPY "1500", KWD "1.250"), so "10.5" vs "10.50" never varies.
 *
 * <p>Spring Boot 3 registers {@code @JsonComponent} beans with its auto-configured ObjectMapper.
 */
@JsonComponent
public class MoneyJsonComponent {

    public static class Serializer extends JsonSerializer<Money> {
        @Override
        public void serialize(Money value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
            gen.writeStartObject();
            gen.writeStringField("amount", value.amount().toPlainString()); // toPlainString: never "1E+3"
            gen.writeStringField("currency", value.currency().getCurrencyCode());
            gen.writeEndObject();
        }
    }

    public static class Deserializer extends JsonDeserializer<Money> {
        @Override
        public Money deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
            JsonNode node = p.readValueAsTree();
            JsonNode amount = node.get("amount");
            JsonNode currency = node.get("currency");
            if (amount == null || currency == null) {
                throw InvalidFormatException.from(p, "Money requires 'amount' and 'currency'", node, Money.class);
            }
            // Accept a JSON number too (lenient), but read it via decimalValue()/text, never doubleValue().
            BigDecimal value = amount.isNumber() ? amount.decimalValue() : new BigDecimal(amount.asText());
            try {
                return new Money(value, Currency.getInstance(currency.asText()));
            } catch (IllegalArgumentException e) { // unknown ISO code or too many decimals -> 400, not 500
                throw InvalidFormatException.from(p, e.getMessage(), node, Money.class);
            }
        }
    }
}
