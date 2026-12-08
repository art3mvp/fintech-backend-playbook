package com.acme.invest.order.config;

import com.acme.invest.order.adapter.out.messaging.KafkaOrderEventPublisher;
import com.acme.invest.order.adapter.out.messaging.OutboxOrderEventPublisher;
import com.acme.invest.order.adapter.out.portfolio.PortfolioBuyingPowerAdapter;
import com.acme.invest.order.adapter.out.pricing.PricingReferencePriceAdapter;
import com.acme.invest.order.application.port.in.PlaceOrderUseCase;
import com.acme.invest.order.application.port.out.BuyingPowerPort;
import com.acme.invest.order.application.port.out.OrderEventPublisher;
import com.acme.invest.order.application.port.out.OrderRepository;
import com.acme.invest.order.application.port.out.ReferencePricePort;
import com.acme.invest.order.application.port.out.UnitOfWork;
import com.acme.invest.order.application.service.PlaceOrderService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;

/**
 * Composition root: the ONLY place that knows which adapter implements which port.
 * The application and domain packages contain no Spring annotations; this class wires them.
 *
 * Mixed style, on purpose: simple adapters (web, JPA, UnitOfWork) are @Component and found by
 * component scan; anything with a choice or external config (which publisher, base URLs,
 * timeouts) is an explicit @Bean here, so the decision is visible in one file.
 */
@Configuration
@EnableConfigurationProperties(OrderServiceConfiguration.DownstreamProperties.class)
public class OrderServiceConfiguration {

    @ConfigurationProperties(prefix = "acme.downstream")
    public record DownstreamProperties(String portfolioBaseUrl, String pricingBaseUrl,
                                       Duration connectTimeout, Duration readTimeout) {
    }

    // ---------- application ----------

    @Bean
    PlaceOrderUseCase placeOrderUseCase(OrderRepository orderRepository,
                                        BuyingPowerPort buyingPowerPort,
                                        ReferencePricePort referencePricePort,
                                        OrderEventPublisher orderEventPublisher,
                                        UnitOfWork unitOfWork,
                                        Clock clock) {
        return new PlaceOrderService(orderRepository, buyingPowerPort, referencePricePort,
                orderEventPublisher, unitOfWork, clock);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC(); // tests replace it with Clock.fixed(...)
    }

    // ---------- outbound: HTTP ----------

    @Bean
    BuyingPowerPort buyingPowerPort(RestClient.Builder builder, DownstreamProperties props) {
        // RestClient.Builder is a prototype-scoped bean in Boot: each injection gets a fresh copy.
        return new PortfolioBuyingPowerAdapter(builder
                .baseUrl(props.portfolioBaseUrl())
                .requestFactory(requestFactory(props))
                .build());
    }

    @Bean
    ReferencePricePort referencePricePort(RestClient.Builder builder, DownstreamProperties props) {
        return new PricingReferencePriceAdapter(builder
                .baseUrl(props.pricingBaseUrl())
                .requestFactory(requestFactory(props))
                .build());
    }

    private static SimpleClientHttpRequestFactory requestFactory(DownstreamProperties props) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(props.connectTimeout()); // never rely on infinite default timeouts
        factory.setReadTimeout(props.readTimeout());
        return factory;
    }

    // ---------- outbound: events (exactly one is active) ----------

    @Bean
    @ConditionalOnProperty(name = "acme.orders.events.delivery", havingValue = "outbox", matchIfMissing = true)
    OrderEventPublisher outboxOrderEventPublisher(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        return new OutboxOrderEventPublisher(jdbcClient, objectMapper);
    }

    @Bean
    @ConditionalOnProperty(name = "acme.orders.events.delivery", havingValue = "direct-kafka")
    OrderEventPublisher kafkaOrderEventPublisher(KafkaTemplate<String, Object> kafkaTemplate) {
        return new KafkaOrderEventPublisher(kafkaTemplate);
    }
}
