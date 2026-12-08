package com.acme.invest.syntax.lang;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Objects;

/**
 * Records: immutable data carriers with validation in the compact constructor.
 *
 * Run: java RecordsDemo.java   (single-file source launcher, JDK 21)
 */
public class RecordsDemo {

    enum Side { BUY, SELL }
    enum OrderType { MARKET, LIMIT }
    enum OrderStatus { NEW, VALIDATED, ROUTED, PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED }

    /** Money: BigDecimal + ISO 4217 currency. Never double. */
    record Money(BigDecimal amount, Currency currency) {
        // Compact constructor: no parameter list, runs BEFORE the fields are assigned.
        // You validate and may REASSIGN the parameters; the fields are assigned implicitly at the end.
        Money {
            Objects.requireNonNull(amount, "amount");
            Objects.requireNonNull(currency, "currency");
            // Normalise scale to the currency's minor units (EUR=2, JPY=0) so that
            // equals()/hashCode() behave (BigDecimal equals is scale-sensitive: 10.0 != 10.00).
            amount = amount.setScale(currency.getDefaultFractionDigits(), RoundingMode.HALF_EVEN);
        }

        // Static factories read better than "new Money(new BigDecimal(...), Currency.getInstance(...))".
        static Money of(String amount, String currencyCode) {
            return new Money(new BigDecimal(amount), Currency.getInstance(currencyCode));
        }

        Money plus(Money other) {
            requireSameCurrency(other);
            return new Money(amount.add(other.amount), currency); // returns a NEW instance: records are immutable
        }

        Money times(BigDecimal factor) {
            return new Money(amount.multiply(factor), currency); // constructor re-applies scale + rounding
        }

        boolean isPositive() { return amount.signum() > 0; }

        private void requireSameCurrency(Money other) {
            if (!currency.equals(other.currency)) {
                throw new IllegalArgumentException("Currency mismatch: " + currency + " vs " + other.currency);
            }
        }
    }

    /** The shared Order type of Acme Invest. */
    record Order(String orderId, String accountId, String isin, Side side, OrderType type,
                 long quantity, BigDecimal limitPrice, OrderStatus status, Instant createdAt) {
        Order {
            Objects.requireNonNull(orderId, "orderId");
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(type, "type");
            if (quantity <= 0) throw new IllegalArgumentException("quantity must be > 0, was " + quantity);
            // Cross-field invariant: a LIMIT order needs a price, a MARKET order must not have one.
            if (type == OrderType.LIMIT && (limitPrice == null || limitPrice.signum() <= 0))
                throw new IllegalArgumentException("LIMIT order needs a positive limitPrice");
            if (type == OrderType.MARKET && limitPrice != null)
                throw new IllegalArgumentException("MARKET order must not carry a limitPrice");
            if (isin == null || !isin.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]"))
                throw new IllegalArgumentException("invalid ISIN: " + isin);
            status = status == null ? OrderStatus.NEW : status; // defaulting is allowed in a compact ctor
        }

        // "Wither": records have no setters, so state transitions produce a copy.
        Order withStatus(OrderStatus newStatus) {
            return new Order(orderId, accountId, isin, side, type, quantity, limitPrice, newStatus, createdAt);
        }

        // Derived value: a method, not a field (records can't declare extra instance fields).
        boolean isTerminal() {
            return switch (status) {
                case FILLED, CANCELLED, REJECTED -> true;
                default -> false;
            };
        }
    }

    /** A record holding a collection must defensively copy it, otherwise it is not really immutable. */
    record Basket(String accountId, List<Order> orders) {
        Basket {
            orders = List.copyOf(orders); // copies AND rejects nulls; no-op if already an immutable list
        }
    }

    /** Records can implement interfaces and have static members, but cannot extend classes. */
    interface HasNotional { Money notional(); }

    record Fill(String tradeId, String orderId, long quantity, Money price) implements HasNotional {
        static final int MAX_QTY = 1_000_000; // static fields are allowed
        @Override public Money notional() { return price.times(BigDecimal.valueOf(quantity)); }
    }

    public static void main(String[] args) {
        var eur10 = Money.of("10", "EUR");
        var eur10b = Money.of("10.000", "EUR");
        System.out.println(eur10);                       // toString generated
        System.out.println(eur10.equals(eur10b));        // true only because the ctor normalised the scale
        System.out.println(eur10.plus(Money.of("0.005", "EUR"))); // 0.005 -> 0.00 (HALF_EVEN) -> 10.00
        System.out.println(Money.of("1500", "JPY"));     // JPY has 0 decimals

        var order = new Order("O-1", "ACC-7", "US0378331005", Side.BUY, OrderType.LIMIT,
                10, new BigDecimal("187.50"), null, Instant.parse("2026-01-05T09:30:00Z"));
        System.out.println(order.status());              // NEW (defaulted)
        var filled = order.withStatus(OrderStatus.FILLED);
        System.out.println(order.isTerminal() + " " + filled.isTerminal());

        try {
            new Order("O-2", "ACC-7", "US0378331005", Side.SELL, OrderType.MARKET,
                    5, new BigDecimal("1"), null, Instant.now());
        } catch (IllegalArgumentException e) {
            System.out.println("rejected: " + e.getMessage());
        }

        var mutable = new java.util.ArrayList<Order>();
        mutable.add(order);
        var basket = new Basket("ACC-7", mutable);
        mutable.add(filled); // does NOT leak into the record thanks to List.copyOf
        System.out.println(basket.orders().size());

        var fill = new Fill("T-1", "O-1", 3, Money.of("187.505", "EUR"));
        System.out.println(fill.notional());             // 187.505 -> 187.50 (HALF_EVEN) * 3 = 562.50

        // Local record: handy for intermediate results inside a method (e.g. in a stream pipeline).
        record IsinQty(String isin, long qty) {}
        System.out.println(new IsinQty("US0378331005", 10));
    }
}

/* Expected output:
Money[amount=10.00, currency=EUR]
true
Money[amount=10.00, currency=EUR]
Money[amount=1500, currency=JPY]
NEW
false true
rejected: MARKET order must not carry a limitPrice
1
Money[amount=562.50, currency=EUR]
IsinQty[isin=US0378331005, qty=10]
*/
