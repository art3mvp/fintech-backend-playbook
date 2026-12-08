package com.acme.invest.order.saga;

import com.acme.invest.common.events.EventEnvelope;
import com.acme.invest.config.TypedListenerFactories;
import com.acme.invest.order.saga.SagaMessages.SagaReply;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Kafka adapter for the saga. Deliberately NOT @Transactional itself: the transactional work is in
 * {@link PlaceOrderSaga#handle}, and we acknowledge only after that method (and its DB commit)
 * returned. With ack-mode MANUAL the offset commit is queued and performed by the container after
 * the listener returns, so it can never precede the DB commit.
 */
@Component
public class SagaReplyListener {

    private final PlaceOrderSaga saga;

    public SagaReplyListener(PlaceOrderSaga saga) {
        this.saga = saga;
    }

    @KafkaListener(id = "place-order-saga", topics = "order-saga.replies.v1",
            containerFactory = "sagaReplyListenerFactory")
    public void onReply(EventEnvelope<SagaReply> reply, Acknowledgment ack) {
        saga.handle(reply);
        ack.acknowledge();
    }

    @Configuration
    static class Config {
        @Bean
        ConcurrentKafkaListenerContainerFactory<String, EventEnvelope<SagaReply>> sagaReplyListenerFactory(
                TypedListenerFactories factories) {
            // Optimistic-lock conflicts or a DB blip are transient: a few quick blocking retries.
            // Blocking (not retry topics) because replies of one saga must stay in order.
            // Without a recoverer, an exhausted record is logged and skipped; the saga then sits in its
            // step until the step_deadline scheduler retries or escalates it (see V3 migration).
            // Add a DeadLetterPublishingRecoverer as in portfolio-service for full traceability.
            return factories.create(new TypeReference<>() { }, new DefaultErrorHandler(new FixedBackOff(1_000L, 5)));
        }
    }
}
