package com.acme.invest.syntax.lang;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;

/**
 * Optional done right: a RETURN type that says "may be absent". Not a field type, not a parameter type,
 * not a collection element, never null itself.
 */
public class OptionalDemo {

    record Position(String accountId, String isin, long quantity, BigDecimal avgPrice) {}
    record Quote(String isin, BigDecimal bid, BigDecimal ask) {}

    static final Map<String, Position> POSITIONS = Map.of(
            "ACC-1|US0378331005", new Position("ACC-1", "US0378331005", 10, new BigDecimal("150.00")));
    static final Map<String, Quote> QUOTES = Map.of(
            "US0378331005", new Quote("US0378331005", new BigDecimal("187.40"), new BigDecimal("187.50")));

    // GOOD: repository-style lookup returns Optional instead of null.
    static Optional<Position> findPosition(String accountId, String isin) {
        return Optional.ofNullable(POSITIONS.get(accountId + "|" + isin)); // ofNullable for maybe-null values
    }

    static Optional<Quote> findQuote(String isin) {
        return Optional.ofNullable(QUOTES.get(isin));
    }

    /** Chaining: map / flatMap / filter / orElse. No isPresent()+get() pairs. */
    static BigDecimal marketValue(String accountId, String isin) {
        return findPosition(accountId, isin)
                .filter(p -> p.quantity() > 0)
                // flatMap because findQuote already returns Optional (map would give Optional<Optional<Quote>>)
                .flatMap(p -> findQuote(p.isin()).map(q -> q.bid().multiply(BigDecimal.valueOf(p.quantity()))))
                .orElse(BigDecimal.ZERO);
    }

    static Position requirePosition(String accountId, String isin) {
        // orElseThrow with a supplier: domain exception with a useful message.
        return findPosition(accountId, isin)
                .orElseThrow(() -> new NoSuchElementException("No position " + isin + " for " + accountId));
    }

    static String expensiveDefault() {
        System.out.println("  (expensiveDefault called)");
        return "DEFAULT";
    }

    public static void main(String[] args) {
        System.out.println(marketValue("ACC-1", "US0378331005"));
        System.out.println(marketValue("ACC-1", "US5949181045"));

        try {
            requirePosition("ACC-2", "US0378331005");
        } catch (NoSuchElementException e) {
            System.out.println(e.getMessage());
        }

        // orElse vs orElseGet: orElse ALWAYS evaluates its argument, even when the value is present.
        Optional<String> present = Optional.of("ACC-1");
        System.out.println("orElse:");
        System.out.println(present.orElse(expensiveDefault()));
        System.out.println("orElseGet:");
        System.out.println(present.orElseGet(OptionalDemo::expensiveDefault)); // lazy: not called

        // ifPresentOrElse (Java 9), or (Java 9), stream (Java 9), isEmpty (Java 11)
        findPosition("ACC-1", "US0378331005").ifPresentOrElse(
                p -> System.out.println("holding " + p.quantity()),
                () -> System.out.println("flat"));
        Optional<Quote> q = findQuote("XX0000000000").or(() -> findQuote("US0378331005")); // fallback source
        System.out.println(q.map(Quote::ask).orElseThrow());
        System.out.println(findQuote("XX0000000000").isEmpty());

        // Optional.stream(): drop empties when looking up many keys.
        List<String> isins = List.of("US0378331005", "XX0000000000");
        List<BigDecimal> asks = isins.stream()
                .map(OptionalDemo::findQuote)
                .flatMap(Optional::stream) // empty Optional -> empty stream
                .map(Quote::ask)
                .toList();
        System.out.println(asks);

        // Optional.of(null) throws NPE immediately; use ofNullable when null is possible.
        try {
            Optional.of(null);
        } catch (NullPointerException e) {
            System.out.println("Optional.of(null) -> NPE");
        }
        // For primitives prefer OptionalInt/OptionalLong/OptionalDouble (no boxing), e.g. IntStream.max().
    }
}

/* Expected output:
1874.00
0
No position US0378331005 for ACC-2
orElse:
  (expensiveDefault called)
ACC-1
orElseGet:
ACC-1
holding 10
187.50
true
[187.50]
Optional.of(null) -> NPE
*/
