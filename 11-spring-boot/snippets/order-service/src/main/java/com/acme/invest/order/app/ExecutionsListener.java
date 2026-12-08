package com.acme.invest.order.app;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * spring-kafka in one paragraph: @KafkaListener methods are registered by a bean post-processor into
 * a KafkaListenerEndpointRegistry; each endpoint gets a ConcurrentMessageListenerContainer with
 * `concurrency` KafkaMessageListenerContainers, each owning ONE KafkaConsumer on its own thread
 * (KafkaConsumer is not thread-safe). The container polls, invokes this method, and commits offsets
 * according to AckMode (default BATCH). Exceptions go to the CommonErrorHandler (DefaultErrorHandler:
 * retry with back-off, then a recoverer such as DeadLetterPublishingRecoverer). A CommonErrorHandler
 * bean is picked up by Boot's auto-configured container factory.
 * Deep dive: ../03-kafka-event-driven/.
 */
@Component
public class ExecutionsListener {

    private final OrderWriter writer;

    public ExecutionsListener(OrderWriter writer) {
        this.writer = writer;
    }

    @KafkaListener(topics = "executions.v1", groupId = "order-service")
    public void onExecution(ExecutionEventV1 execution) {
        // Throwing here (e.g. optimistic lock conflict) -> DefaultErrorHandler retries the record.
        writer.applyFill(execution);
    }
}
