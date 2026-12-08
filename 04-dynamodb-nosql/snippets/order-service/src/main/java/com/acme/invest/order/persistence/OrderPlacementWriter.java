package com.acme.invest.order.persistence;

import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderStatus;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.IdempotentParameterMismatchException;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.ReturnValuesOnConditionCheckFailure;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Places an order atomically with TransactWriteItems (all-or-nothing, up to 100 items / 4 MB):
 *
 *  1. Put   IDEMP#acct#key        condition attribute_not_exists(PK)   -> exactly-once per client key
 *  2. Update ACCT#acct CASH#ccy   (BUY)  available -= amount, reserved += amount, if available >= amount
 *     Update ACCT#acct POS#isin   (SELL) availableQuantity -= qty, if availableQuantity >= qty
 *  3. Put   ORDER#id ORDER        condition attribute_not_exists(PK)
 *
 * Why one transaction: without it, a crash between "reserve cash" and "insert order" leaks a
 * reservation (cash blocked, no order) or creates an order that was never funded.
 *
 * Cost: every item in a transaction is written twice (prepare + commit), so 3 items of <= 1 KB
 * cost 6 WCU, and capacity is consumed even when the transaction is cancelled.
 *
 * Domain note: in Acme Invest the cash LEDGER lives in portfolio-service (Aurora). This CASH item is
 * order-service's "buying power" projection: credited from ledger events, debited by reservations
 * here, so the hot path (place order) never needs a synchronous call to another service.
 */
public class OrderPlacementWriter {

    private static final Duration IDEMPOTENCY_TTL = Duration.ofHours(24);

    private final DynamoDbClient dynamo;
    private final TableSchema<OrderItem> orderSchema;
    private final Clock clock;

    public OrderPlacementWriter(DynamoDbClient dynamo, TableSchema<OrderItem> orderSchema, Clock clock) {
        this.dynamo = dynamo;
        this.orderSchema = orderSchema;
        this.clock = clock;
    }

    public sealed interface PlacementResult {
        record Placed(String orderId) implements PlacementResult { }
        /** Same idempotency key, same payload: return the original result, do nothing. */
        record Duplicate(String originalOrderId) implements PlacementResult { }
        /** Same idempotency key, DIFFERENT payload: a client bug; reject (HTTP 422 / 409). */
        record IdempotencyKeyReused(String originalOrderId) implements PlacementResult { }
        record InsufficientBuyingPower() implements PlacementResult { }
    }

    /**
     * @param reservation for BUY: cash to block (limit price x qty, or a quote plus a collar for MARKET);
     *                    ignored for SELL, which reserves shares instead
     * @param requestHash hash of the canonical request body, to detect key reuse with another payload
     */
    public PlacementResult place(Order order, Money reservation, String idempotencyKey, String requestHash) {
        if (order.status() != OrderStatus.NEW) {
            throw new IllegalArgumentException("only NEW orders can be placed");
        }
        var request = TransactWriteItemsRequest.builder()
                .transactItems(
                        idempotencyPut(order, idempotencyKey, requestHash),
                        reservationUpdate(order, reservation),
                        orderPut(order))
                // SDK-level retry safety: same token within 10 minutes = same transaction, applied once.
                // It complements (does not replace) the IDEMP item, which lives for 24h.
                .clientRequestToken(Keys.clientRequestToken(order.accountId(), idempotencyKey, order.orderId()))
                .build();
        try {
            dynamo.transactWriteItems(request);
            return new PlacementResult.Placed(order.orderId());
        } catch (TransactionCanceledException e) {
            return interpret(e, requestHash);
        } catch (IdempotentParameterMismatchException e) {
            // same (account, key, orderId) but a different payload within the token window
            return new PlacementResult.IdempotencyKeyReused(order.orderId());
        }
    }

    // CancellationReasons are in the same order as transactItems: [0]=idempotency, [1]=reservation, [2]=order
    private PlacementResult interpret(TransactionCanceledException e, String requestHash) {
        List<CancellationReason> reasons = e.cancellationReasons();
        if (isConditionFailure(reasons, 0)) {
            Map<String, AttributeValue> previous = reasons.get(0).item(); // ALL_OLD returned on failure
            String originalOrderId = previous.get("orderId").s();
            return requestHash.equals(previous.get("requestHash").s())
                    ? new PlacementResult.Duplicate(originalOrderId)
                    : new PlacementResult.IdempotencyKeyReused(originalOrderId);
        }
        if (isConditionFailure(reasons, 1)) {
            return new PlacementResult.InsufficientBuyingPower();
        }
        // TransactionConflict (another transaction touching the same items), throttling, or an
        // orderId collision: the SDK does not retry a cancelled transaction, so surface it as
        // retryable; replaying with the same idempotency key is safe by construction.
        throw new RetryablePlacementException("order placement cancelled: " + reasons, e);
    }

    private static boolean isConditionFailure(List<CancellationReason> reasons, int index) {
        return reasons.size() > index && "ConditionalCheckFailed".equals(reasons.get(index).code());
    }

    private TransactWriteItem idempotencyPut(Order order, String idempotencyKey, String requestHash) {
        long expiresAt = clock.instant().plus(IDEMPOTENCY_TTL).getEpochSecond(); // TTL: Number, epoch SECONDS
        return TransactWriteItem.builder().put(Put.builder()
                .tableName(Keys.TABLE)
                .item(Map.of(
                        "PK", AttributeValue.fromS(Keys.idempotencyPk(order.accountId(), idempotencyKey)),
                        "SK", AttributeValue.fromS(Keys.IDEMPOTENCY_SK),
                        "entityType", AttributeValue.fromS("IDEMPOTENCY"),
                        "orderId", AttributeValue.fromS(order.orderId()),
                        "requestHash", AttributeValue.fromS(requestHash),
                        "expiresAt", AttributeValue.fromN(Long.toString(expiresAt))))
                .conditionExpression("attribute_not_exists(PK)")
                // gives us the stored orderId/requestHash inside the cancellation reason: no extra read
                .returnValuesOnConditionCheckFailure(ReturnValuesOnConditionCheckFailure.ALL_OLD)
                .build()).build();
    }

    private TransactWriteItem reservationUpdate(Order order, Money reservation) {
        Update update = switch (order.side()) {
            case BUY -> {
                if (!reservation.isPositive()) {
                    throw new IllegalArgumentException("BUY needs a positive cash reservation");
                }
                yield Update.builder()
                        .tableName(Keys.TABLE)
                        .key(Map.of(
                                "PK", AttributeValue.fromS(Keys.accountPk(order.accountId())),
                                "SK", AttributeValue.fromS(Keys.cashSk(reservation.currency().getCurrencyCode()))))
                        .updateExpression("SET #available = #available - :amt, #reserved = #reserved + :amt, "
                                + "#version = #version + :one")
                        // attribute_exists guards against UpdateItem's upsert behaviour creating a phantom
                        // cash item with negative balance for an account that has no cash in this currency
                        .conditionExpression("attribute_exists(PK) AND #available >= :amt")
                        .expressionAttributeNames(Map.of(
                                "#available", "available", "#reserved", "reserved", "#version", "version"))
                        .expressionAttributeValues(Map.of(
                                ":amt", AttributeValue.fromN(reservation.toDynamoNumber()),
                                ":one", AttributeValue.fromN("1")))
                        .build();
            }
            case SELL -> Update.builder()
                    .tableName(Keys.TABLE)
                    .key(Map.of(
                            "PK", AttributeValue.fromS(Keys.accountPk(order.accountId())),
                            "SK", AttributeValue.fromS(Keys.positionSk(order.isin()))))
                    .updateExpression("SET #availableQty = #availableQty - :qty")
                    .conditionExpression("attribute_exists(PK) AND #availableQty >= :qty") // no short selling
                    .expressionAttributeNames(Map.of("#availableQty", "availableQuantity"))
                    .expressionAttributeValues(Map.of(":qty", AttributeValue.fromN(order.quantity().toPlainString())))
                    .build();
        };
        return TransactWriteItem.builder().update(update).build();
    }

    private TransactWriteItem orderPut(Order order) {
        OrderItem item = OrderItem.from(order);
        item.setVersion(1L); // low-level path: the VersionedRecordExtension is not involved, so set it explicitly
        Map<String, AttributeValue> attributes = orderSchema.itemToMap(item, true); // true = skip null attributes
        return TransactWriteItem.builder().put(Put.builder()
                .tableName(Keys.TABLE)
                .item(attributes)
                .conditionExpression("attribute_not_exists(PK)")
                .build()).build();
    }

    public static final class RetryablePlacementException extends RuntimeException {
        public RetryablePlacementException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Helper for callers computing the BUY reservation of a LIMIT order. */
    public static Money limitReservation(Order order) {
        return order.limitPrice().multiply(order.quantity());
    }
}
