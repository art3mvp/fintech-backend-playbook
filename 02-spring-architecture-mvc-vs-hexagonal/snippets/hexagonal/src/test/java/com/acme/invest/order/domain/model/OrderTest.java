package com.acme.invest.order.domain.model;

import com.acme.invest.order.domain.event.OrderPlaced;
import com.acme.invest.order.domain.exception.IllegalOrderStateException;
import com.acme.invest.order.domain.exception.InsufficientBuyingPowerException;
import com.acme.invest.order.domain.exception.InsufficientPositionException;
import com.acme.invest.order.domain.exception.InvalidOrderException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Pure unit tests: no Spring context, no mocks, no database. Runs in milliseconds.
 * This is the main testability payoff of a rich, framework-free domain model.
 */
class OrderTest {

    private static final Instant NOW = Instant.parse("2026-03-02T09:30:00Z");
    private static final Isin APPLE = new Isin("US0378331005");
    private static final AccountId ACCOUNT = new AccountId("ACC-1");

    private static Order limitBuy(String qty, String price) {
        return Order.newOrder(OrderId.newId(), ACCOUNT, APPLE, Side.BUY, OrderType.LIMIT,
                Quantity.of(qty), Money.of(price, "USD"), NOW);
    }

    @Nested
    class Creation {

        @Test
        void limitOrderWithoutPriceIsRejected() {
            assertThatThrownBy(() -> Order.newOrder(OrderId.newId(), ACCOUNT, APPLE, Side.BUY,
                    OrderType.LIMIT, Quantity.of("1"), null, NOW))
                    .isInstanceOf(InvalidOrderException.class);
        }

        @Test
        void marketOrderWithPriceIsRejected() {
            assertThatThrownBy(() -> Order.newOrder(OrderId.newId(), ACCOUNT, APPLE, Side.BUY,
                    OrderType.MARKET, Quantity.of("1"), Money.of("10", "USD"), NOW))
                    .isInstanceOf(InvalidOrderException.class);
        }

        @Test
        void newOrderStartsInNewStatusWithoutEvents() {
            var order = limitBuy("10", "150.00");
            assertThat(order.status()).isEqualTo(OrderStatus.NEW);
            assertThat(order.pullEvents()).isEmpty();
        }
    }

    @Nested
    class Validation {

        @Test
        void buyWithEnoughCashBecomesValidatedAndRaisesOrderPlaced() {
            var order = limitBuy("10", "150.00"); // notional 1500.00 USD
            var bp = new BuyingPower(Money.of("1500.00", "USD"), Quantity.of("0"));

            order.validate(bp, null, NOW);

            assertThat(order.status()).isEqualTo(OrderStatus.VALIDATED);
            assertThat(order.pullEvents()).singleElement().isInstanceOf(OrderPlaced.class);
            assertThat(order.pullEvents()).as("events are drained once").isEmpty();
        }

        @Test
        void buyWithoutEnoughCashIsRejectedAndStateIsUnchanged() {
            var order = limitBuy("10", "150.00");
            var bp = new BuyingPower(Money.of("1499.99", "USD"), Quantity.of("0"));

            assertThatThrownBy(() -> order.validate(bp, null, NOW))
                    .isInstanceOf(InsufficientBuyingPowerException.class);
            assertThat(order.status()).isEqualTo(OrderStatus.NEW);
            assertThat(order.pullEvents()).isEmpty();
        }

        @Test
        void marketBuyReservesReferencePricePlusBuffer() {
            var order = Order.newOrder(OrderId.newId(), ACCOUNT, APPLE, Side.BUY, OrderType.MARKET,
                    Quantity.of("10"), null, NOW);
            // 100.00 * 1.05 * 10 = 1050.00
            assertThat(order.estimatedNotional(Money.of("100.00", "USD"))).isEqualTo(Money.of("1050.00", "USD"));
        }

        @Test
        void sellNeedsSellableUnits() {
            var order = Order.newOrder(OrderId.newId(), ACCOUNT, APPLE, Side.SELL, OrderType.LIMIT,
                    Quantity.of("5"), Money.of("150", "USD"), NOW);
            var bp = new BuyingPower(Money.of("0", "USD"), Quantity.of("4.5"));

            assertThatThrownBy(() -> order.validate(bp, null, NOW))
                    .isInstanceOf(InsufficientPositionException.class);
        }

        @Test
        void cannotValidateTwice() {
            var order = limitBuy("1", "10");
            var bp = new BuyingPower(Money.of("100", "USD"), Quantity.of("0"));
            order.validate(bp, null, NOW);

            assertThatThrownBy(() -> order.validate(bp, null, NOW))
                    .isInstanceOf(IllegalOrderStateException.class);
        }
    }
}
