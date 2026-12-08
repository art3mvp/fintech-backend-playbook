package com.acme.invest.order.service;

import com.acme.invest.order.client.PortfolioClient;
import com.acme.invest.order.client.PortfolioClient.BuyingPowerResponse;
import com.acme.invest.order.client.PricingClient;
import com.acme.invest.order.controller.dto.PlaceOrderRequest;
import com.acme.invest.order.entity.OrderEntity;
import com.acme.invest.order.entity.OrderEntity.OrderType;
import com.acme.invest.order.entity.OrderEntity.Side;
import com.acme.invest.order.exception.BusinessRuleException;
import com.acme.invest.order.messaging.OrderPlacedEvent;
import com.acme.invest.order.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

/**
 * Layered unit test: every collaborator is a Mockito mock and the test verifies INTERACTIONS.
 * It works and is fast, but: (1) to test one business rule (buying power) you must stub HTTP
 * client DTOs; (2) the test breaks when you refactor how the service calls its collaborators,
 * even if behaviour is unchanged; (3) the rule cannot be tested apart from the orchestration.
 */
@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock OrderRepository orderRepository;
    @Mock PortfolioClient portfolioClient;
    @Mock PricingClient pricingClient;
    @Mock ApplicationEventPublisher events;

    OrderService service;

    @BeforeEach
    void setUp() {
        service = new OrderService(orderRepository, portfolioClient, pricingClient, events,
                Clock.fixed(Instant.parse("2026-03-02T09:30:00Z"), ZoneOffset.UTC));
    }

    @Test
    void savesAndPublishesWhenCashIsSufficient() {
        given(portfolioClient.getBuyingPower("ACC-1", "US0378331005", "USD"))
                .willReturn(new BuyingPowerResponse("ACC-1", new BigDecimal("1500.00"), "USD", BigDecimal.ZERO));

        service.placeOrder("ACC-1", new PlaceOrderRequest("US0378331005", Side.BUY, OrderType.LIMIT,
                new BigDecimal("10"), new BigDecimal("150.00"), "USD"));

        then(orderRepository).should().save(any(OrderEntity.class));
        then(events).should().publishEvent(any(OrderPlacedEvent.class));
    }

    @Test
    void rejectsWhenCashIsInsufficient() {
        given(portfolioClient.getBuyingPower("ACC-1", "US0378331005", "USD"))
                .willReturn(new BuyingPowerResponse("ACC-1", new BigDecimal("1499.99"), "USD", BigDecimal.ZERO));

        assertThatThrownBy(() -> service.placeOrder("ACC-1", new PlaceOrderRequest("US0378331005", Side.BUY,
                OrderType.LIMIT, new BigDecimal("10"), new BigDecimal("150.00"), "USD")))
                .isInstanceOf(BusinessRuleException.class);

        then(orderRepository).should(never()).save(any());
        then(events).shouldHaveNoInteractions();
    }
}
