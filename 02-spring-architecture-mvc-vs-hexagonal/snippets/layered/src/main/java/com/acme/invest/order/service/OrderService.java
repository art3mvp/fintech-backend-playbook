package com.acme.invest.order.service;

import com.acme.invest.order.client.PortfolioClient;
import com.acme.invest.order.client.PricingClient;
import com.acme.invest.order.controller.dto.OrderResponse;
import com.acme.invest.order.controller.dto.PlaceOrderRequest;
import com.acme.invest.order.entity.OrderEntity;
import com.acme.invest.order.entity.OrderEntity.OrderStatus;
import com.acme.invest.order.entity.OrderEntity.OrderType;
import com.acme.invest.order.entity.OrderEntity.Side;
import com.acme.invest.order.exception.BusinessRuleException;
import com.acme.invest.order.messaging.OrderPlacedEvent;
import com.acme.invest.order.repository.OrderRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.UUID;

/**
 * Classic layered service ("transaction script"): one method does validation, remote calls,
 * business rules, persistence and event publishing, operating on an anemic entity.
 *
 * Honest assessment: for this single use case it is SHORTER and perfectly readable. Its costs
 * appear later: rules duplicated in cancelOrder/amendOrder, tests needing Mockito for 5 beans,
 * and the service importing web DTOs, JPA entities and HTTP-client types at once.
 */
@Service
public class OrderService {

    private static final BigDecimal MARKET_ORDER_BUFFER = new BigDecimal("1.05");

    private final OrderRepository orderRepository;
    private final PortfolioClient portfolioClient;
    private final PricingClient pricingClient;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public OrderService(OrderRepository orderRepository, PortfolioClient portfolioClient,
                        PricingClient pricingClient, ApplicationEventPublisher events, Clock clock) {
        this.orderRepository = orderRepository;
        this.portfolioClient = portfolioClient;
        this.pricingClient = pricingClient;
        this.events = events;
        this.clock = clock;
    }

    // Typical but questionable: the whole method is one transaction, so the two HTTP calls below
    // run while a DB connection is held. Under load or a slow portfolio-service this exhausts
    // the Hikari pool. (Fixable in layered too: do the reads before a narrower transaction.)
    @Transactional
    public OrderResponse placeOrder(String accountId, PlaceOrderRequest req) {
        // --- validation rules, written inline ---
        if (req.type() == OrderType.LIMIT && req.limitPrice() == null) {
            throw new BusinessRuleException("ORDER_INVALID", "LIMIT order requires a limit price");
        }
        if (req.type() == OrderType.MARKET && req.limitPrice() != null) {
            throw new BusinessRuleException("ORDER_INVALID", "MARKET order must not carry a limit price");
        }

        // --- reference price and currency ---
        BigDecimal price;
        String currency;
        if (req.type() == OrderType.LIMIT) {
            price = req.limitPrice();
            currency = req.currency();
        } else {
            var quote = pricingClient.getQuote(req.isin());
            price = (req.side() == Side.BUY ? quote.ask() : quote.bid()).multiply(MARKET_ORDER_BUFFER);
            currency = quote.currency();
        }

        // --- buying power check ---
        var bp = portfolioClient.getBuyingPower(accountId, req.isin(), currency);
        if (req.side() == Side.BUY) {
            var required = price.multiply(req.quantity());
            if (bp.availableCash().compareTo(required) < 0) {
                throw new BusinessRuleException("INSUFFICIENT_BUYING_POWER",
                        "Needs " + required + " " + currency + ", available " + bp.availableCash());
            }
        } else if (bp.sellableQuantity().compareTo(req.quantity()) < 0) {
            throw new BusinessRuleException("INSUFFICIENT_POSITION", "Not enough sellable units");
        }

        // --- persist ---
        var order = new OrderEntity();
        order.setId(UUID.randomUUID());
        order.setAccountId(accountId);
        order.setIsin(req.isin());
        order.setSide(req.side());
        order.setType(req.type());
        order.setQuantity(req.quantity());
        order.setLimitPrice(req.limitPrice());
        order.setCurrency(req.type() == OrderType.LIMIT ? req.currency() : null);
        order.setStatus(OrderStatus.VALIDATED); // NEW -> VALIDATED is implicit: nobody checks the transition
        order.setCreatedAt(clock.instant());
        orderRepository.save(order);

        // --- publish: Spring application event, delivered to Kafka after commit (see listener) ---
        events.publishEvent(new OrderPlacedEvent(order.getId(), accountId, req.isin(), req.side().name(),
                req.type().name(), req.quantity(), req.limitPrice(), order.getCurrency(), order.getCreatedAt()));

        return OrderResponse.from(order);
    }
}
