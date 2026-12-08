package com.acme.invest.notification;

import com.acme.invest.common.events.EventEnvelope;
import com.acme.invest.config.TypedListenerFactories;
import com.acme.invest.order.events.OrderEvent;
import com.fasterxml.jackson.core.type.TypeReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.listener.ContainerProperties.AckMode;
import org.springframework.kafka.retrytopic.DltStrategy;
import org.springframework.kafka.retrytopic.SameIntervalTopicReuseStrategy;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * notification-service: sends push/e-mail when an order changes. NON-BLOCKING retries fit here:
 * the e-mail provider may be down for minutes, and a delayed "order cancelled" notification must
 * not hold up notifications for other accounts on the same partition. Strict ordering is not
 * needed (each message is self-contained; a late one is still correct).
 *
 * <p>Topics used: orders.v1-notification-retry-0..2 (10s, 30s, 90s) and orders.v1-notification-dlt.
 * A retry-topic consumer pauses its partition until the record's due time instead of sleeping,
 * so it never exceeds max.poll.interval.ms and never blocks the main topic.
 */
@Component
public class OrderNotificationListener {

    private static final Logger log = LoggerFactory.getLogger(OrderNotificationListener.class);

    private final NotificationSender sender;

    public OrderNotificationListener(NotificationSender sender) {
        this.sender = sender;
    }

    @RetryableTopic(
            attempts = "4",                                          // 1 original + 3 retries
            backoff = @Backoff(delay = 10_000, multiplier = 3.0, maxDelay = 300_000),
            retryTopicSuffix = "-notification-retry",
            dltTopicSuffix = "-notification-dlt",
            sameIntervalTopicReuseStrategy = SameIntervalTopicReuseStrategy.SINGLE_TOPIC,
            exclude = {IllegalArgumentException.class},              // bad data: straight to DLT
            dltStrategy = DltStrategy.FAIL_ON_ERROR,
            autoCreateTopics = "false")                              // topics come from IaC in prod
    @KafkaListener(id = "notification-orders", topics = "orders.v1", groupId = "notification-service",
            containerFactory = "orderEventListenerFactory")
    public void onOrderEvent(EventEnvelope<OrderEvent> event) {
        // Idempotency still matters: a retry can follow a send that actually succeeded but timed out.
        // The provider call carries event.eventId() as its idempotency key.
        switch (event.payload()) {
            case OrderEvent.OrderPlaced p -> sender.send(p.accountId(), "order.placed", event.eventId());
            case OrderEvent.OrderCancelled c -> sender.send(c.accountId(), "order.cancelled", event.eventId());
            case OrderEvent.OrderRejected r -> sender.send(r.accountId(), "order.rejected", event.eventId());
        }
    }

    @DltHandler
    public void onDeadLetter(EventEnvelope<OrderEvent> event,
                             @Header(KafkaHeaders.DLT_ORIGINAL_TOPIC) String originalTopic,
                             @Header(KafkaHeaders.DLT_EXCEPTION_MESSAGE) String error) {
        // Notifications are not money: log + metric + alert is enough; no automatic replay.
        log.error("Notification for event {} from {} dead-lettered: {}", event.eventId(), originalTopic, error);
    }

    /** Port to the push/e-mail provider (adapter not shown). */
    public interface NotificationSender {
        void send(UUID accountId, String template, UUID idempotencyKey);
    }

    @Configuration
    static class Config {
        @Bean
        ConcurrentKafkaListenerContainerFactory<String, EventEnvelope<OrderEvent>> orderEventListenerFactory(
                TypedListenerFactories factories) {
            // No error handler: the retry-topic infrastructure installs its own (it publishes the
            // failed record to the next retry topic / DLT). Offsets are committed per record here
            // because this listener has no Acknowledgment parameter.
            var factory = factories.<EventEnvelope<OrderEvent>>create(new TypeReference<>() { }, null);
            factory.getContainerProperties().setAckMode(AckMode.RECORD);
            return factory;
        }
    }
}
