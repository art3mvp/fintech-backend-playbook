package com.acme.invest.order.persistence;

import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderStatus;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbIndex;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Expression;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.model.Page;
import software.amazon.awssdk.enhanced.dynamodb.model.PutItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.ReturnValue;
import software.amazon.awssdk.services.dynamodb.model.ReturnValuesOnConditionCheckFailure;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

/**
 * Order access patterns on the single table. Uses the Enhanced Client for typed CRUD/queries and
 * drops to the low-level client where it needs expressions the mapper cannot express
 * (REMOVE of index keys, IN conditions, heterogeneous item collections).
 */
public class OrderRepository {

    private static final int MAX_OPTIMISTIC_RETRIES = 3;

    private final DynamoDbTable<OrderItem> table;
    private final DynamoDbIndex<OrderItem> byAccount;   // GSI1
    private final DynamoDbIndex<OrderItem> openByAccount; // GSI2 (sparse)
    private final DynamoDbIndex<OrderItem> openByDay;   // GSI3 (sparse, sharded, KEYS_ONLY)
    private final DynamoDbClient lowLevel;
    private final PageCursor cursors;
    private final Clock clock;

    public OrderRepository(DynamoDbTable<OrderItem> table, DynamoDbClient lowLevel, PageCursor cursors, Clock clock) {
        this.table = table;
        this.byAccount = table.index(Keys.GSI1);
        this.openByAccount = table.index(Keys.GSI2);
        this.openByDay = table.index(Keys.GSI3);
        this.lowLevel = lowLevel;
        this.cursors = cursors;
        this.clock = clock;
    }

    public record OrderPage(List<Order> orders, Optional<String> nextCursor) {
    }

    public record TradeView(String tradeId, BigDecimal quantity, Money price, Instant executedAt) {
    }

    public record OrderWithTrades(Order order, List<TradeView> trades) {
    }

    // ------------------------------------------------------------------ writes

    /**
     * Idempotent create: a retried request with the same orderId does not overwrite the first write.
     * attribute_not_exists(PK) is evaluated against the item with the SAME primary key, i.e. "does an
     * item with this exact PK+SK already exist". (The VersionedRecordExtension also adds its own
     * attribute_not_exists(version) for a null version; both conditions are ANDed.)
     *
     * @return true if created, false if it already existed
     */
    public boolean createIfAbsent(Order order) {
        var request = PutItemEnhancedRequest.builder(OrderItem.class)
                .item(OrderItem.from(order))
                .conditionExpression(Expression.builder().expression("attribute_not_exists(PK)").build())
                .build();
        try {
            table.putItem(request);
            return true;
        } catch (ConditionalCheckFailedException alreadyThere) {
            return false;
        }
    }

    /**
     * Optimistic locking with the Enhanced Client: read, change, write back. The version attribute
     * makes the write conditional on "nobody changed it since my read". On conflict, re-read and
     * re-apply the business rule (never blindly re-send the stale object).
     */
    public Order transition(String orderId, OrderStatus next) {
        for (int attempt = 1; ; attempt++) {
            OrderItem current = Optional.ofNullable(table.getItem(r -> r
                            .key(orderKey(orderId))
                            .consistentRead(true)))   // read-modify-write must start from the latest value
                    .orElseThrow(() -> new OrderNotFoundException(orderId));

            Order updated = current.toDomain().withStatus(next); // business rule re-checked on every attempt
            current.setStatus(updated.status());
            current.setUpdatedAt(clock.instant());
            current.refreshOpenOrderKeys();                    // nulls -> attributes REMOVED -> leaves sparse indexes
            try {
                return table.updateItem(current).toDomain();   // adds "version = :read" and increments it
            } catch (ConditionalCheckFailedException concurrentChange) {
                if (attempt == MAX_OPTIMISTIC_RETRIES) {
                    throw new ConcurrentOrderUpdateException(orderId, concurrentChange);
                }
            }
        }
    }

    /**
     * Same idea in one round trip with the low-level client: the condition carries the business rule
     * ("still open") so no prior read is needed. ALL_OLD on failure tells us why it failed without
     * a second read (e.g. "already FILLED").
     * (Domain simplification: a ROUTED order really needs a venue cancel acknowledgement before it is
     * CANCELLED; the DynamoDB mechanics are the same for a PENDING_CANCEL step.)
     */
    public CancelResult cancel(String orderId) {
        var request = UpdateItemRequest.builder()
                .tableName(Keys.TABLE)
                .key(Map.of("PK", AttributeValue.fromS(Keys.orderPk(orderId)),
                        "SK", AttributeValue.fromS(Keys.ORDER_SK)))
                .updateExpression("SET #status = :cancelled, #updatedAt = :now, #version = #version + :one "
                        + "REMOVE GSI2PK, GSI2SK, GSI3PK, GSI3SK")
                .conditionExpression("#status IN (:new, :validated, :routed, :partial)")
                .expressionAttributeNames(Map.of(
                        "#status", "status",           // "status" is a DynamoDB reserved word
                        "#updatedAt", "updatedAt",
                        "#version", "version"))
                .expressionAttributeValues(Map.of(
                        ":cancelled", AttributeValue.fromS(OrderStatus.CANCELLED.name()),
                        ":new", AttributeValue.fromS(OrderStatus.NEW.name()),
                        ":validated", AttributeValue.fromS(OrderStatus.VALIDATED.name()),
                        ":routed", AttributeValue.fromS(OrderStatus.ROUTED.name()),
                        ":partial", AttributeValue.fromS(OrderStatus.PARTIALLY_FILLED.name()),
                        ":now", AttributeValue.fromS(clock.instant().toString()),
                        ":one", AttributeValue.fromN("1")))
                .returnValues(ReturnValue.ALL_NEW)
                .returnValuesOnConditionCheckFailure(ReturnValuesOnConditionCheckFailure.ALL_OLD)
                .build();
        try {
            lowLevel.updateItem(request);
            return new CancelResult.Cancelled(orderId);
        } catch (ConditionalCheckFailedException e) {
            if (e.item() == null || e.item().isEmpty()) {
                return new CancelResult.NotFound(orderId);
            }
            return new CancelResult.NotCancellable(orderId, OrderStatus.valueOf(e.item().get("status").s()));
        }
    }

    public sealed interface CancelResult {
        record Cancelled(String orderId) implements CancelResult { }
        record NotCancellable(String orderId, OrderStatus currentStatus) implements CancelResult { }
        record NotFound(String orderId) implements CancelResult { }
    }

    // ------------------------------------------------------------------ reads

    /** AP: order by id. GetItem = 1 request, 0.5 RCU eventually consistent for an item <= 4 KB. */
    public Optional<Order> findById(String orderId, boolean consistent) {
        return Optional.ofNullable(table.getItem(r -> r.key(orderKey(orderId)).consistentRead(consistent)))
                .map(OrderItem::toDomain);
    }

    /** Raw item incl. version, for writers that build their own conditional expressions. */
    Optional<OrderItem> findItemConsistent(String orderId) {
        return Optional.ofNullable(table.getItem(r -> r.key(orderKey(orderId)).consistentRead(true)));
    }

    /**
     * AP: orders of an account in a time window, newest first, paginated.
     * Query on GSI1 with BETWEEN on the composite sort key ORDER#<ts>#<orderId>.
     * GSIs only support eventually consistent reads: a just-placed order can be missing for a moment.
     */
    public OrderPage findByAccount(String accountId, Instant from, Instant to, int pageSize, String cursor) {
        String gsiPk = Keys.accountPk(accountId);
        var condition = QueryConditional.sortBetween(
                Key.builder().partitionValue(gsiPk).sortValue(Keys.orderTimelineFrom(from)).build(),
                Key.builder().partitionValue(gsiPk).sortValue(Keys.orderTimelineTo(to)).build());

        var request = QueryEnhancedRequest.builder()
                .queryConditional(condition)
                .scanIndexForward(false)                         // newest first
                .limit(pageSize)                                 // max items EVALUATED per page, not a guarantee of results
                .exclusiveStartKey(cursors.decode(cursor, "GSI1PK", gsiPk))
                .build();

        // One page only: the API is paginated, so do not let the SDK iterate through everything.
        Page<OrderItem> page = byAccount.query(request).iterator().next();
        return new OrderPage(
                page.items().stream().map(OrderItem::toDomain).toList(),
                Optional.ofNullable(cursors.encode(page.lastEvaluatedKey())));
    }

    /**
     * AP: open orders of an account. GSI2 is sparse: only items that carry GSI2PK are in it, so this
     * reads open orders only, with no filter expression and no wasted RCUs on filled history.
     */
    public List<Order> findOpenOrders(String accountId) {
        var condition = QueryConditional.keyEqualTo(Key.builder().partitionValue(Keys.accountPk(accountId)).build());
        return openByAccount.query(r -> r.queryConditional(condition)).stream()
                .flatMap(page -> page.items().stream())          // iterating pages follows LastEvaluatedKey for us
                .map(OrderItem::toDomain)
                .toList();
    }

    /**
     * AP: all open orders of a trading day (end-of-day expiry of DAY orders).
     * GSI3 is write-sharded into N partition keys, so the read fans out to N queries.
     * Each query is blocking I/O, which is exactly what virtual threads are good at.
     * GSI3 is KEYS_ONLY: only PK/SK/GSI3 keys are projected, so we return ids and let the caller
     * cancel each order through the normal, conditional write path.
     */
    public List<String> openOrderIdsFor(LocalDate tradeDate) {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = IntStream.range(0, Keys.OPEN_ORDER_SHARDS)
                    .mapToObj(shard -> executor.submit(() -> queryShard(tradeDate, shard)))
                    .toList();
            return futures.stream().flatMap(f -> {
                try {
                    return f.get().stream();
                } catch (Exception e) {
                    throw new IllegalStateException("shard query failed", e);
                }
            }).toList();
        }
    }

    private List<String> queryShard(LocalDate tradeDate, int shard) {
        var condition = QueryConditional.keyEqualTo(
                Key.builder().partitionValue(Keys.openOrderShardPk(tradeDate, shard)).build());
        return openByDay.query(r -> r.queryConditional(condition)).stream()
                .flatMap(page -> page.items().stream())
                .map(OrderItem::getGsi3sk)                       // GSI3SK holds the orderId
                .toList();
    }

    /**
     * AP: order with its trades in ONE request. Order and trades share PK=ORDER#id (adjacency list /
     * item collection), so a single Query returns both. The items have different shapes, so we use
     * the low-level client and dispatch on the sort key prefix instead of forcing one bean type.
     */
    public Optional<OrderWithTrades> findWithTrades(String orderId) {
        var request = QueryRequest.builder()
                .tableName(Keys.TABLE)
                .keyConditionExpression("PK = :pk")
                .expressionAttributeValues(Map.of(":pk", AttributeValue.fromS(Keys.orderPk(orderId))))
                .consistentRead(true)
                .build();

        Order order = null;
        var trades = new java.util.ArrayList<TradeView>();
        for (Map<String, AttributeValue> item : lowLevel.queryPaginator(request).items()) {
            String sk = item.get("SK").s();
            if (sk.equals(Keys.ORDER_SK)) {
                order = table.tableSchema().mapToItem(item).toDomain(); // reuse the bean mapping for the order item
            } else if (sk.startsWith(Keys.TRADE_PREFIX)) {
                trades.add(new TradeView(
                        item.get("tradeId").s(),
                        new BigDecimal(item.get("quantity").n()),
                        new Money(new BigDecimal(item.get("price").n()), Currency.getInstance(item.get("currency").s())),
                        Instant.parse(item.get("executedAt").s())));
            }
        }
        return order == null ? Optional.empty() : Optional.of(new OrderWithTrades(order, List.copyOf(trades)));
    }

    private static Key orderKey(String orderId) {
        return Key.builder().partitionValue(Keys.orderPk(orderId)).sortValue(Keys.ORDER_SK).build();
    }

    public static final class OrderNotFoundException extends RuntimeException {
        public OrderNotFoundException(String orderId) {
            super("order not found: " + orderId);
        }
    }

    public static final class ConcurrentOrderUpdateException extends RuntimeException {
        public ConcurrentOrderUpdateException(String orderId, Throwable cause) {
            super("order " + orderId + " kept changing concurrently", cause);
        }
    }
}
