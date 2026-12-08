package com.acme.invest.order.stream;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.DynamodbEvent;
import com.amazonaws.services.lambda.runtime.events.DynamodbEvent.DynamodbStreamRecord;
import com.amazonaws.services.lambda.runtime.events.StreamsEventResponse;
import com.amazonaws.services.lambda.runtime.events.models.dynamodb.AttributeValue;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.serialization.StringSerializer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.Future;

/**
 * DynamoDB Streams -> Lambda -> Kafka (orders.v1): change data capture instead of a transactional outbox.
 *
 * Why this replaces the outbox: the order write and the "event" are the same atomic DynamoDB write;
 * the stream is the durable log of committed changes. No dual write, no outbox table to poll.
 *
 * Guarantees to design around:
 *  - per-item ordering in the stream; we key Kafka by orderId so per-order order is kept downstream;
 *  - at-least-once delivery to THIS function (retries re-deliver records) -> consumers dedupe on eventId;
 *  - records are kept 24h: if this function is broken for longer, changes are lost -> alarm on IteratorAge.
 *
 * The event source mapping (see terraform) filters to entityType = ORDER, uses
 * ReportBatchItemFailures, bisect-on-error, bounded retries and an on-failure destination.
 */
public class OrderStreamHandler implements RequestHandler<DynamodbEvent, StreamsEventResponse> {

    private static final String TOPIC = "orders.v1";
    private static final ObjectMapper JSON = new ObjectMapper();

    // Created once per execution environment (cold start) and reused across invocations.
    private static final KafkaProducer<String, String> PRODUCER = createProducer();

    /** Public event contract: no PK/SK/GSI names leak out of the service. */
    public record OrderStatusChanged(
            String eventId,          // orderId:version -> deterministic, consumers dedupe on it
            String orderId,
            String accountId,
            String isin,
            String status,
            String previousStatus,   // null on creation
            String filledQuantity,   // decimal as string: never a JSON double for money/quantities
            long version,
            String occurredAt) {
    }

    @Override
    public StreamsEventResponse handleRequest(DynamodbEvent event, Context context) {
        List<DynamodbStreamRecord> records = event.getRecords();
        List<Future<RecordMetadata>> sends = new ArrayList<>(records.size());
        List<String> sequenceNumbers = new ArrayList<>(records.size());

        // Send everything first (the producer batches and pipelines), then check results in order.
        // A plain loop: we need the index to pair each send with its stream sequence number.
        for (DynamodbStreamRecord record : records) {
            toEvent(record).ifPresentOrElse(
                    e -> sends.add(PRODUCER.send(new ProducerRecord<>(TOPIC, e.orderId(), json(e)))),
                    () -> sends.add(null));                              // skipped record: nothing to wait for
            sequenceNumbers.add(record.getDynamodb().getSequenceNumber());
        }
        PRODUCER.flush();

        for (int i = 0; i < sends.size(); i++) {
            Future<RecordMetadata> send = sends.get(i);
            if (send == null) {
                continue;
            }
            try {
                send.get();
            } catch (Exception e) {
                context.getLogger().log("publish failed at seq " + sequenceNumbers.get(i) + ": " + e);
                // Report the FIRST failure only: Lambda checkpoints before it and retries from there,
                // which preserves per-item ordering. Later records (even if they were sent) are redelivered,
                // which is fine because consumers are idempotent on eventId.
                return new StreamsEventResponse(List.of(
                        new StreamsEventResponse.BatchItemFailure(sequenceNumbers.get(i))));
            }
        }
        return new StreamsEventResponse(List.of());
    }

    private static Optional<OrderStatusChanged> toEvent(DynamodbStreamRecord record) {
        // REMOVE: orders are never deleted by the app; TTL deletes would show up here as service deletions
        // (userIdentity principal = dynamodb.amazonaws.com) and must not become business events.
        if ("REMOVE".equals(record.getEventName())) {
            return Optional.empty();
        }
        Map<String, AttributeValue> now = record.getDynamodb().getNewImage();
        Map<String, AttributeValue> before = record.getDynamodb().getOldImage(); // needs NEW_AND_OLD_IMAGES
        String status = s(now, "status");
        String previousStatus = before == null ? null : s(before, "status");

        // Only publish real state changes, not e.g. updatedAt-only touches.
        if (Objects.equals(status, previousStatus)
                && Objects.equals(s(now, "filledQuantity"), before == null ? null : s(before, "filledQuantity"))) {
            return Optional.empty();
        }
        long version = Long.parseLong(now.get("version").getN());
        String orderId = s(now, "orderId");
        return Optional.of(new OrderStatusChanged(
                orderId + ":" + version,
                orderId,
                s(now, "accountId"),
                s(now, "isin"),
                status,
                previousStatus,
                s(now, "filledQuantity"),
                version,
                s(now, "updatedAt")));
    }

    /** Reads S or N as string; returns null when absent. */
    private static String s(Map<String, AttributeValue> image, String name) {
        AttributeValue v = image.get(name);
        if (v == null) {
            return null;
        }
        return v.getS() != null ? v.getS() : v.getN();
    }

    private static String json(OrderStatusChanged e) {
        try {
            return JSON.writeValueAsString(e); // Jackson 2.12+ serializes records out of the box
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static KafkaProducer<String, String> createProducer() {
        var props = new Properties();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, System.getenv("KAFKA_BOOTSTRAP_SERVERS"));
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.ACKS_CONFIG, "all");
        props.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");      // no duplicates from producer retries
        props.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, "30000");    // must be < Lambda timeout
        props.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, "10000");
        props.put(ProducerConfig.LINGER_MS_CONFIG, "5");
        // For Amazon MSK with IAM auth add security.protocol=SASL_SSL, sasl.mechanism=AWS_MSK_IAM and the
        // aws-msk-iam-auth callback handler; for other clusters, the cluster's own SASL/TLS settings.
        props.put(ProducerConfig.CLIENT_ID_CONFIG, "order-stream-lambda");
        return new KafkaProducer<>(props);
    }
}
