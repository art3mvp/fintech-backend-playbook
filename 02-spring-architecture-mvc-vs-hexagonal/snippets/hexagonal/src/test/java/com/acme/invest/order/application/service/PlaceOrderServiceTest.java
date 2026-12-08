package com.acme.invest.order.application.service;

import com.acme.invest.order.application.fakes.InMemoryOrderRepository;
import com.acme.invest.order.application.fakes.RecordingOrderEventPublisher;
import com.acme.invest.order.application.fakes.StubMarketPorts.ImmediateUnitOfWork;
import com.acme.invest.order.application.fakes.StubMarketPorts.StubBuyingPower;
import com.acme.invest.order.application.fakes.StubMarketPorts.StubPrices;
import com.acme.invest.order.application.port.in.PlaceOrderCommand;
import com.acme.invest.order.domain.event.OrderPlaced;
import com.acme.invest.order.domain.exception.InsufficientBuyingPowerException;
import com.acme.invest.order.domain.model.AccountId;
import com.acme.invest.order.domain.model.Isin;
import com.acme.invest.order.domain.model.Money;
import com.acme.invest.order.domain.model.OrderStatus;
import com.acme.invest.order.domain.model.OrderType;
import com.acme.invest.order.domain.model.Quantity;
import com.acme.invest.order.domain.model.Side;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Use-case test with FAKE adapters: still no Spring, still milliseconds, but exercises the
 * real orchestration + the real domain together. Compare with the layered OrderServiceTest,
 * which needs Mockito for every collaborator.
 */
class PlaceOrderServiceTest {

    private static final AccountId ACCOUNT = new AccountId("ACC-1");
    private static final Isin ASML = new Isin("NL0010273215");
    private static final Instant NOW = Instant.parse("2026-03-02T09:30:00Z");

    private InMemoryOrderRepository orders;
    private RecordingOrderEventPublisher events;
    private StubBuyingPower buyingPower;
    private StubPrices prices;
    private ImmediateUnitOfWork unitOfWork;
    private PlaceOrderService service;

    @BeforeEach
    void setUp() {
        orders = new InMemoryOrderRepository();
        events = new RecordingOrderEventPublisher();
        buyingPower = new StubBuyingPower();
        prices = new StubPrices();
        unitOfWork = new ImmediateUnitOfWork();
        service = new PlaceOrderService(orders, buyingPower, prices, events, unitOfWork,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void placesMarketBuyWhenCashCoversPricePlusBuffer() {
        prices.given(ASML, Money.of("600.00", "EUR"));
        buyingPower.given(ACCOUNT, Money.of("1260.00", "EUR"), Quantity.of("0")); // 600 * 1.05 * 2

        var result = service.placeOrder(new PlaceOrderCommand(ACCOUNT, ASML, Side.BUY, OrderType.MARKET,
                Quantity.of("2"), null));

        assertThat(result.status()).isEqualTo(OrderStatus.VALIDATED);
        assertThat(orders.findById(result.orderId())).isPresent();
        assertThat(events.published()).singleElement()
                .isInstanceOfSatisfying(OrderPlaced.class, e -> {
                    assertThat(e.orderId()).isEqualTo(result.orderId());
                    assertThat(e.occurredAt()).isEqualTo(NOW);
                });
        assertThat(unitOfWork.transactions).isEqualTo(1);
    }

    @Test
    void rejectedOrderIsNeitherStoredNorPublished() {
        buyingPower.given(ACCOUNT, Money.of("100.00", "EUR"), Quantity.of("0"));

        assertThatThrownBy(() -> service.placeOrder(new PlaceOrderCommand(ACCOUNT, ASML, Side.BUY,
                OrderType.LIMIT, Quantity.of("1"), Money.of("600.00", "EUR"))))
                .isInstanceOf(InsufficientBuyingPowerException.class);

        assertThat(orders.all()).isEmpty();
        assertThat(events.published()).isEmpty();
        assertThat(unitOfWork.transactions).as("no transaction opened for a rejected order").isZero();
    }
}
