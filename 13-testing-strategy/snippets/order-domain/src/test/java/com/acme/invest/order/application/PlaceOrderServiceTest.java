package com.acme.invest.order.application;

import com.acme.invest.order.application.OrderEvent.OrderPlaced;
import com.acme.invest.order.application.OrderEvent.OrderRejected;
import com.acme.invest.order.domain.FeeCalculator;
import com.acme.invest.order.domain.FeeSchedule;
import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderStatus;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;

/**
 * Unit test of the use case. What is mocked and what is not is deliberate:
 * <ul>
 *   <li>Ports to other processes (repository, Kafka, pricing, portfolio) are mocked: they are the
 *       boundaries of this unit and the things whose interaction we want to verify.</li>
 *   <li>FeeCalculator, Money and Order are REAL: they are pure values/functions. Mocking them would
 *       test the mock setup instead of the behaviour, and break on every refactoring.</li>
 *   <li>The id generator is a lambda (a fake), and time is a fixed Clock (also a fake).</li>
 * </ul>
 * MockitoExtension uses strict stubs by default: an unused stubbing, or a stubbing called with
 * different arguments, fails the test. That catches tests that silently stopped testing anything.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("PlaceOrderService")
class PlaceOrderServiceTest {

    private static final Instant NOW = Instant.parse("2026-03-02T09:30:00Z");
    private static final Currency EUR = Currency.getInstance("EUR");
    private static final String ISIN = "DE0007164600";

    @Mock OrderRepository orders;
    @Mock OrderEventPublisher events;
    @Mock QuoteProvider quotes;
    @Mock CashReservationPort cash;

    @Captor ArgumentCaptor<Order> savedOrder;
    @Captor ArgumentCaptor<OrderEvent> publishedEvent;

    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final FeeCalculator fees =
            new FeeCalculator(Map.of(EUR, new FeeSchedule(new BigDecimal("10"), Money.of("1.00", "EUR"))));

    private PlaceOrderService service;

    @BeforeEach
    void setUp() {
        OrderIdGenerator ids = () -> "ord-1";
        service = new PlaceOrderService(orders, events, quotes, cash, fees, ids, clock);
    }

    @Nested
    @DisplayName("LIMIT buy")
    class LimitBuy {

        @Test
        void reserves_notional_plus_commission_then_saves_and_publishes() {
            // given: 10 x 150.00 = 1500.00 notional, 10 bps = 1.50 commission
            var expectedReservation = Money.of("1501.50", "EUR");
            given(cash.reserve("acc-1", "ord-1", expectedReservation)).willReturn(true);

            // when
            var result = service.place(limitBuy("10", "150.00"));

            // then: the outcome...
            assertThat(result).isEqualTo(new PlaceOrderResult.Accepted("ord-1"));

            // ...the state handed to the repository...
            then(orders).should().save(savedOrder.capture());
            assertThat(savedOrder.getValue())
                    .returns(OrderStatus.VALIDATED, Order::status)
                    .returns(NOW, Order::createdAt);

            // ...and the event contract, field by field (this is what downstream services consume)
            then(events).should().publish(publishedEvent.capture());
            assertThat(publishedEvent.getValue())
                    .isInstanceOfSatisfying(OrderPlaced.class, placed -> {
                        assertThat(placed.orderId()).isEqualTo("ord-1");
                        assertThat(placed.reservedAmount()).isEqualTo(expectedReservation);
                        assertThat(placed.quantity()).isEqualByComparingTo("10");
                        assertThat(placed.occurredAt()).isEqualTo(NOW);
                    });

            // a LIMIT order must not depend on the pricing service being up
            then(quotes).shouldHaveNoInteractions();
        }

        @Test
        void persists_before_publishing() {
            given(cash.reserve(any(), any(), any())).willReturn(true);

            service.place(limitBuy("1", "10.00"));

            // Order matters when the publisher writes to an outbox in the same transaction
            InOrder inOrder = inOrder(orders, events);
            inOrder.verify(orders).save(any());
            inOrder.verify(events).publish(any());
        }

        @Test
        void insufficient_funds_rejects_the_order_with_a_reason() {
            given(cash.reserve(any(), any(), any())).willReturn(false);

            var result = service.place(limitBuy("10", "150.00"));

            assertThat(result).isEqualTo(new PlaceOrderResult.Rejected("ord-1", "INSUFFICIENT_FUNDS"));
            then(orders).should().save(savedOrder.capture());
            assertThat(savedOrder.getValue().status()).isEqualTo(OrderStatus.REJECTED);
            then(events).should().publish(publishedEvent.capture());
            assertThat(publishedEvent.getValue())
                    .isInstanceOfSatisfying(OrderRejected.class,
                            rejected -> assertThat(rejected.reason()).isEqualTo("INSUFFICIENT_FUNDS"));
        }
    }

    @Nested
    @DisplayName("MARKET buy")
    class MarketBuy {

        @Test
        void reserves_against_the_ask_plus_slippage_buffer() {
            // 3 x (100.00 x 1.02) = 306.00; commission 0.306 -> 0.31 < minimum -> 1.00; total 307.00
            given(quotes.latestQuote(ISIN)).willReturn(quoteAged(Duration.ofSeconds(1)));
            given(cash.reserve("acc-1", "ord-1", Money.of("307.00", "EUR"))).willReturn(true);

            var result = service.place(marketBuy("3"));

            assertThat(result).isInstanceOf(PlaceOrderResult.Accepted.class);
        }

        @Test
        void a_quote_older_than_five_seconds_is_never_used_to_reserve_cash() {
            // The fixed clock makes "6 seconds old" exact. With Instant.now() this test would be
            // either impossible or flaky (it would depend on how fast the machine runs it).
            given(quotes.latestQuote(ISIN)).willReturn(quoteAged(Duration.ofSeconds(6)));

            var result = service.place(marketBuy("3"));

            assertThat(result).isEqualTo(new PlaceOrderResult.Rejected("ord-1", "STALE_QUOTE"));
            then(cash).should(never()).reserve(any(), any(), any());
        }
    }

    @Test
    void a_sell_does_not_touch_cash_or_prices() {
        var result = service.place(new PlaceOrderCommand("acc-1", ISIN, Side.SELL, OrderType.MARKET,
                new BigDecimal("2"), null));

        assertThat(result).isInstanceOf(PlaceOrderResult.Accepted.class);
        then(cash).shouldHaveNoInteractions();
        then(quotes).shouldHaveNoInteractions();
    }

    // --- helpers keep the tests about behaviour, not about object construction ---

    private static PlaceOrderCommand limitBuy(String qty, String price) {
        return new PlaceOrderCommand("acc-1", ISIN, Side.BUY, OrderType.LIMIT, new BigDecimal(qty), Money.of(price, "EUR"));
    }

    private static PlaceOrderCommand marketBuy(String qty) {
        return new PlaceOrderCommand("acc-1", ISIN, Side.BUY, OrderType.MARKET, new BigDecimal(qty), null);
    }

    private static Quote quoteAged(Duration age) {
        return new Quote(ISIN, Money.of("99.90", "EUR"), Money.of("100.00", "EUR"), NOW.minus(age));
    }
}
