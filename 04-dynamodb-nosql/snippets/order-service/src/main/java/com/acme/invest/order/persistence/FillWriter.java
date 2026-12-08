package com.acme.invest.order.persistence;

import com.acme.invest.order.domain.Fill;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderStatus;
import com.acme.invest.order.domain.Side;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Applies a fill consumed from executions.v1 (at-least-once). Three writes, one transaction:
 *
 *  1. Put    ORDER#o TRADE#ts#t   attribute_not_exists(PK)  -> dedupe: a redelivered fill is a no-op
 *  2. Update ORDER#o ORDER        version = :read           -> optimistic lock on the order
 *  3. Update ACCT#a  POS#isin     ADD quantity / costBasis   -> upsert of the position projection
 *
 * The trade insert is the idempotency guard: because its key is derived from venue data
 * (executedAt + tradeId), a duplicate delivery hits the same key and the whole transaction is
 * cancelled with ConditionalCheckFailed on item [0], which we treat as "already applied".
 *
 * Why not just "ADD filledQuantity :q" without reading? ADD is atomic but NOT idempotent:
 * a retried ADD double-counts. The conditional trade insert in the same transaction is what makes
 * the atomic counter safe to retry.
 */
public class FillWriter {

    private static final int MAX_ATTEMPTS = 3;

    private final DynamoDbClient dynamo;
    private final OrderRepository orders;
    private final Clock clock;

    public FillWriter(DynamoDbClient dynamo, OrderRepository orders, Clock clock) {
        this.dynamo = dynamo;
        this.orders = orders;
        this.clock = clock;
    }

    public enum Outcome { APPLIED, ALREADY_APPLIED }

    public Outcome apply(Fill fill) {
        for (int attempt = 1; ; attempt++) {
            // ONE consistent read gives both the state and the version we will condition on
            OrderItem current = orders.findItemConsistent(fill.orderId())
                    .orElseThrow(() -> new OrderRepository.OrderNotFoundException(fill.orderId()));
            long version = current.getVersion();
            Order order = current.toDomain();

            BigDecimal newFilled = order.filledQuantity().add(fill.quantity());
            if (newFilled.compareTo(order.quantity()) > 0) {
                // A redelivered final fill looks like an overfill (the order is already FILLED), so check
                // the dedupe key before raising the alarm.
                if (tradeExists(fill)) {
                    return Outcome.ALREADY_APPLIED;
                }
                throw new IllegalStateException("overfill on order " + order.orderId()); // alert, do not swallow
            }
            OrderStatus next = newFilled.compareTo(order.quantity()) == 0
                    ? OrderStatus.FILLED : OrderStatus.PARTIALLY_FILLED;

            var request = TransactWriteItemsRequest.builder()
                    .transactItems(tradePut(fill), orderUpdate(order, newFilled, next, version), positionUpdate(fill))
                    .build();
            try {
                dynamo.transactWriteItems(request);
                return Outcome.APPLIED;
            } catch (TransactionCanceledException e) {
                List<CancellationReason> reasons = e.cancellationReasons();
                if ("ConditionalCheckFailed".equals(reasons.get(0).code())) {
                    return Outcome.ALREADY_APPLIED;     // the trade item exists: duplicate delivery
                }
                boolean versionConflict = "ConditionalCheckFailed".equals(reasons.get(1).code());
                boolean txConflict = reasons.stream().anyMatch(r -> "TransactionConflict".equals(r.code()));
                if ((versionConflict || txConflict) && attempt < MAX_ATTEMPTS) {
                    continue;                           // re-read and recompute: someone changed the order
                }
                throw e;                                // let the Kafka consumer retry / dead-letter
            }
        }
    }

    private boolean tradeExists(Fill fill) {
        return dynamo.getItem(GetItemRequest.builder()
                .tableName(Keys.TABLE)
                .key(Map.of("PK", AttributeValue.fromS(Keys.orderPk(fill.orderId())),
                        "SK", AttributeValue.fromS(Keys.tradeSk(fill.executedAt(), fill.tradeId()))))
                .projectionExpression("PK")
                .consistentRead(true)
                .build()).hasItem();
    }

    private TransactWriteItem tradePut(Fill fill) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("PK", AttributeValue.fromS(Keys.orderPk(fill.orderId())));
        item.put("SK", AttributeValue.fromS(Keys.tradeSk(fill.executedAt(), fill.tradeId())));
        item.put("GSI1PK", AttributeValue.fromS(Keys.accountPk(fill.accountId())));  // trades of an account by time
        item.put("GSI1SK", AttributeValue.fromS(Keys.tradeTimelineSk(fill.executedAt(), fill.tradeId())));
        item.put("entityType", AttributeValue.fromS("TRADE"));
        item.put("tradeId", AttributeValue.fromS(fill.tradeId()));
        item.put("orderId", AttributeValue.fromS(fill.orderId()));
        item.put("accountId", AttributeValue.fromS(fill.accountId()));
        item.put("isin", AttributeValue.fromS(fill.isin()));
        item.put("side", AttributeValue.fromS(fill.side().name()));
        item.put("quantity", AttributeValue.fromN(fill.quantity().toPlainString()));
        item.put("price", AttributeValue.fromN(fill.price().toDynamoNumber()));
        item.put("currency", AttributeValue.fromS(fill.price().currency().getCurrencyCode()));
        item.put("executedAt", AttributeValue.fromS(fill.executedAt().toString()));
        return TransactWriteItem.builder().put(Put.builder()
                .tableName(Keys.TABLE)
                .item(item)
                .conditionExpression("attribute_not_exists(PK)")
                .build()).build();
    }

    private TransactWriteItem orderUpdate(Order order, BigDecimal newFilled, OrderStatus next, long readVersion) {
        // A FILLED order leaves the sparse open-order indexes in the same atomic write.
        String update = "SET filledQuantity = :filled, #status = :status, updatedAt = :now, #version = :next"
                + (next.isOpen() ? "" : " REMOVE GSI2PK, GSI2SK, GSI3PK, GSI3SK");
        return TransactWriteItem.builder().update(Update.builder()
                .tableName(Keys.TABLE)
                .key(Map.of("PK", AttributeValue.fromS(Keys.orderPk(order.orderId())),
                        "SK", AttributeValue.fromS(Keys.ORDER_SK)))
                .updateExpression(update)
                .conditionExpression("#version = :read")
                .expressionAttributeNames(Map.of("#status", "status", "#version", "version"))
                .expressionAttributeValues(Map.of(
                        ":filled", AttributeValue.fromN(newFilled.toPlainString()),
                        ":status", AttributeValue.fromS(next.name()),
                        ":now", AttributeValue.fromS(clock.instant().toString()),
                        ":read", AttributeValue.fromN(Long.toString(readVersion)),
                        ":next", AttributeValue.fromN(Long.toString(readVersion + 1))))
                .build()).build();
    }

    private TransactWriteItem positionUpdate(Fill fill) {
        boolean buy = fill.side() == Side.BUY;
        BigDecimal qty = buy ? fill.quantity() : fill.quantity().negate();
        BigDecimal cost = buy ? fill.grossAmount().amount() : fill.grossAmount().amount().negate(); // simplified cost basis
        // UpdateItem is an upsert: the first BUY creates the position item. SET ... if_not_exists keeps
        // the static attributes and GSI1 keys written once. For SELL the shares were already taken out
        // of availableQuantity at order placement, so only quantity moves here.
        String expression = "SET entityType = if_not_exists(entityType, :type), accountId = :acct, isin = :isin, "
                + "currency = :ccy, GSI1PK = :instr, GSI1SK = :acctPk, updatedAt = :now "
                + "ADD quantity :qty, costBasis :cost" + (buy ? ", availableQuantity :qty" : "");
        return TransactWriteItem.builder().update(Update.builder()
                .tableName(Keys.TABLE)
                .key(Map.of("PK", AttributeValue.fromS(Keys.accountPk(fill.accountId())),
                        "SK", AttributeValue.fromS(Keys.positionSk(fill.isin()))))
                .updateExpression(expression)
                .expressionAttributeValues(Map.of(
                        ":type", AttributeValue.fromS("POSITION"),
                        ":acct", AttributeValue.fromS(fill.accountId()),
                        ":isin", AttributeValue.fromS(fill.isin()),
                        ":ccy", AttributeValue.fromS(fill.price().currency().getCurrencyCode()),
                        ":instr", AttributeValue.fromS(Keys.instrumentPk(fill.isin())),
                        ":acctPk", AttributeValue.fromS(Keys.accountPk(fill.accountId())),
                        ":now", AttributeValue.fromS(clock.instant().toString()),
                        ":qty", AttributeValue.fromN(qty.toPlainString()),
                        ":cost", AttributeValue.fromN(cost.toPlainString())))
                .build()).build();
    }
}
