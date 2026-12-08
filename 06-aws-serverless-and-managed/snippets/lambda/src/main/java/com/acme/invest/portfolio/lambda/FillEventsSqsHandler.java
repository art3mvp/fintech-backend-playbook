package com.acme.invest.portfolio.lambda;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.LambdaLogger;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse.BatchItemFailure;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import com.amazonaws.services.lambda.runtime.events.SQSEvent.SQSMessage;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.lambda.powertools.idempotency.Idempotency;
import software.amazon.lambda.powertools.idempotency.IdempotencyConfig;
import software.amazon.lambda.powertools.idempotency.IdempotencyKey;
import software.amazon.lambda.powertools.idempotency.Idempotent;
import software.amazon.lambda.powertools.idempotency.persistence.dynamodb.DynamoDBPersistenceStore;

/**
 * portfolio-service: consumes FillExecuted events (EventBridge -> SQS -> Lambda) and updates positions and cash.
 *
 * Contract with the event source mapping:
 *  - FunctionResponseTypes = ReportBatchItemFailures, otherwise the returned failures are ignored
 *    and one bad message makes the whole batch retry.
 *  - Queue visibility timeout >= 6 x function timeout (+ batching window), redrive to a DLQ after N receives.
 *
 * Two layers of idempotency:
 *  1. Powertools @Idempotent keyed by fillId: skips repeated work and returns the cached result.
 *  2. A conditional write inside the DynamoDB transaction (see DynamoDbPositionUpdater): the money-relevant guard.
 */
public class FillEventsSqsHandler implements RequestHandler<SQSEvent, SQSBatchResponse> {

    // Static/constructor init runs once per execution environment (and is captured by SnapStart).
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false) // tolerate additive schema changes
            .configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true);  // never let money pass through double

    private final PositionUpdater positionUpdater;

    /** Constructor used by the Lambda runtime. */
    public FillEventsSqsHandler() {
        this(new DynamoDbPositionUpdater(
                DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build(),
                System.getenv("POSITIONS_TABLE"),
                Clock.systemUTC()));
    }

    /** Constructor for tests: inject a fake updater. */
    FillEventsSqsHandler(PositionUpdater positionUpdater) {
        this.positionUpdater = positionUpdater;
        Idempotency.config()
                .withPersistenceStore(DynamoDBPersistenceStore.builder()
                        .withTableName(System.getenv("IDEMPOTENCY_TABLE"))
                        .build())
                .withConfig(IdempotencyConfig.builder()
                        // Must outlive the longest possible redelivery (DLQ redrive, replay) or the cache is useless.
                        .withExpiration(Duration.ofHours(24))
                        .build())
                .configure();
    }

    @Override
    public SQSBatchResponse handleRequest(SQSEvent event, Context context) {
        Idempotency.registerLambdaContext(context); // lets Powertools size INPROGRESS expiry to the remaining time
        LambdaLogger log = context.getLogger();

        List<BatchItemFailure> failures = new ArrayList<>();
        boolean fifo = false;
        boolean stopProcessing = false;

        // A plain loop on purpose: for FIFO queues we must stop at the first failure and report every
        // remaining message as failed too, otherwise a later message for the same group could overtake it.
        for (SQSMessage message : event.getRecords()) {
            fifo = message.getEventSourceArn() != null && message.getEventSourceArn().endsWith(".fifo");
            if (stopProcessing) {
                failures.add(new BatchItemFailure(message.getMessageId()));
                continue;
            }
            try {
                FillExecuted fill = parse(message.getBody());
                PositionUpdater.ApplyResult result = applyOnce(fill.fillId(), fill);
                log.log("fill applied fillId=%s duplicate=%s".formatted(result.fillId(), result.duplicate()));
            } catch (Exception e) {
                // Includes poison messages (parse errors): we still report them, so the redrive policy moves them to
                // the DLQ after maxReceiveCount and we keep the evidence. Also covers Powertools'
                // "already in progress" error when a duplicate runs concurrently: retrying later is correct.
                log.log("fill failed messageId=%s receiveCount=%s error=%s".formatted(
                        message.getMessageId(),
                        message.getAttributes() == null ? "?" : message.getAttributes().get("ApproximateReceiveCount"),
                        e.toString()));
                failures.add(new BatchItemFailure(message.getMessageId()));
                stopProcessing = fifo;
            }
        }
        // Empty list = whole batch succeeded; Lambda deletes only the messages not listed here.
        return new SQSBatchResponse(failures);
    }

    /**
     * Idempotent unit of work. The key is the business id (fillId), not the SQS messageId: the same fill can
     * arrive in two different SQS messages if EventBridge delivers it twice.
     */
    @Idempotent
    PositionUpdater.ApplyResult applyOnce(@IdempotencyKey String fillId, FillExecuted fill) {
        return positionUpdater.apply(fill);
    }

    /** SQS body is the full EventBridge envelope; the payload is under "detail". */
    static FillExecuted parse(String body) throws java.io.IOException {
        JsonNode envelope = MAPPER.readTree(body);
        JsonNode detail = envelope.path("detail");
        if (detail.isMissingNode() || !"FillExecuted".equals(envelope.path("detail-type").asText())) {
            throw new IllegalArgumentException("not a FillExecuted event");
        }
        return MAPPER.treeToValue(detail, FillExecuted.class);
    }
}
