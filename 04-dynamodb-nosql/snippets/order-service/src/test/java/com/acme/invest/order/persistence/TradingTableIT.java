package com.acme.invest.order.persistence;

import com.acme.invest.order.domain.Fill;
import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderStatus;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;
import com.acme.invest.order.persistence.OrderPlacementWriter.PlacementResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.GlobalSecondaryIndex;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.Projection;
import software.amazon.awssdk.services.dynamodb.model.ProjectionType;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Integration test against DynamoDB Local in a container (Testcontainers + JUnit 5).
 *
 * Why DynamoDB Local and not LocalStack here: it is AWS's own emulator for exactly this API, starts in
 * about a second, and needs no account. Recent LocalStack releases require an auth token (also in CI),
 * so pick LocalStack when you need several AWS services together (Streams -> Lambda, SQS, ...).
 *
 * Neither emulator reproduces throttling, partition limits, GSI propagation delay or real latency:
 * they test logic (keys, conditions, transactions), not performance or capacity.
 */
@Testcontainers
class TradingTableIT {

    @Container
    static final GenericContainer<?> DYNAMO = new GenericContainer<>(DockerImageName.parse("amazon/dynamodb-local:latest")) // pin a version in real builds
            .withCommand("-jar", "DynamoDBLocal.jar", "-inMemory", "-sharedDb")
            .withExposedPorts(8000);

    /** Must match non_key_attributes of GSI2 in dynamodb.tf. */
    static final java.util.List<String> GSI2_ATTRIBUTES = java.util.List.of("orderId", "accountId", "isin", "side",
            "type", "quantity", "filledQuantity", "limitPrice", "currency", "status", "createdAt", "version");

    static DynamoDbClient client;
    static DynamoDbTable<OrderItem> orderTable;
    static OrderRepository orders;
    static OrderPlacementWriter placement;
    static FillWriter fills;

    final Clock clock = Clock.fixed(Instant.parse("2026-12-08T09:30:00Z"), ZoneOffset.UTC);
    String accountId;

    @BeforeAll
    static void createTable() {
        client = DynamoDbClient.builder()
                .endpointOverride(URI.create("http://" + DYNAMO.getHost() + ":" + DYNAMO.getMappedPort(8000)))
                .region(Region.EU_WEST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local")))
                .build();

        // Same shape as snippets/terraform/dynamodb.tf (keep them in sync, or generate one from the other)
        client.createTable(t -> t
                .tableName(Keys.TABLE)
                .billingMode(BillingMode.PAY_PER_REQUEST)
                .attributeDefinitions(Stream.of("PK", "SK", "GSI1PK", "GSI1SK", "GSI2PK", "GSI2SK", "GSI3PK", "GSI3SK")
                        .map(n -> AttributeDefinition.builder().attributeName(n).attributeType(ScalarAttributeType.S).build())
                        .toList())
                .keySchema(key("PK", KeyType.HASH), key("SK", KeyType.RANGE))
                .globalSecondaryIndexes(
                        gsi(Keys.GSI1, "GSI1PK", "GSI1SK", ProjectionType.ALL),
                        gsi(Keys.GSI2, "GSI2PK", "GSI2SK", ProjectionType.INCLUDE),
                        gsi(Keys.GSI3, "GSI3PK", "GSI3SK", ProjectionType.KEYS_ONLY)));

        var enhanced = DynamoDbEnhancedClient.builder().dynamoDbClient(client).build();
        var orderSchema = TableSchema.fromBean(OrderItem.class);
        var clock = Clock.systemUTC();
        orderTable = enhanced.table(Keys.TABLE, orderSchema);
        orders = new OrderRepository(orderTable, client,
                new PageCursor("0123456789abcdef0123456789abcdef".getBytes()), clock);
        placement = new OrderPlacementWriter(client, orderSchema, clock);
        fills = new FillWriter(client, orders, clock);
    }

    @BeforeEach
    void seedAccount() {
        accountId = "A" + UUID.randomUUID().toString().substring(0, 8); // isolation without truncating the table
        client.putItem(p -> p.tableName(Keys.TABLE).item(Map.of(
                "PK", AttributeValue.fromS(Keys.accountPk(accountId)),
                "SK", AttributeValue.fromS(Keys.cashSk("EUR")),
                "entityType", AttributeValue.fromS("CASH"),
                "currency", AttributeValue.fromS("EUR"),
                "available", AttributeValue.fromN("1000.00"),
                "reserved", AttributeValue.fromN("0"),
                "version", AttributeValue.fromN("1"))));
    }

    @Test
    void placingTwiceWithSameIdempotencyKeyCreatesOneOrderAndReservesOnce() {
        Order order = limitBuy("10", "50.00", clock.instant());

        PlacementResult first = placement.place(order, Money.of("500.00", "EUR"), "key-1", "hash-1");
        // client retries after a timeout, generating a NEW orderId but the SAME idempotency key
        Order retry = limitBuy("10", "50.00", clock.instant());
        PlacementResult second = placement.place(retry, Money.of("500.00", "EUR"), "key-1", "hash-1");

        assertThat(first).isEqualTo(new PlacementResult.Placed(order.orderId()));
        assertThat(second).isEqualTo(new PlacementResult.Duplicate(order.orderId()));
        assertThat(cash("available")).isEqualByComparingTo("500.00");   // reserved once, not twice
        assertThat(orders.findById(retry.orderId(), true)).isEmpty();
    }

    @Test
    void insufficientBuyingPowerCancelsTheWholeTransaction() {
        Order order = limitBuy("100", "50.00", clock.instant());          // 5000 EUR > 1000 EUR

        PlacementResult result = placement.place(order, Money.of("5000.00", "EUR"), "key-2", "hash-2");

        assertThat(result).isInstanceOf(PlacementResult.InsufficientBuyingPower.class);
        assertThat(orders.findById(order.orderId(), true)).isEmpty();      // nothing was written
        assertThat(cash("available")).isEqualByComparingTo("1000.00");
    }

    @Test
    void duplicateFillIsAppliedOnceAndFilledOrderLeavesTheSparseIndex() {
        Order order = limitBuy("10", "50.00", clock.instant());
        placement.place(order, Money.of("500.00", "EUR"), "key-3", "hash-3");
        assertThat(orders.findOpenOrders(accountId)).extracting(Order::orderId).containsExactly(order.orderId());

        Fill fill = new Fill("T-1", order.orderId(), accountId, order.isin(), Side.BUY,
                new BigDecimal("10"), Money.of("49.90", "EUR"), clock.instant().plusSeconds(1));

        assertThat(fills.apply(fill)).isEqualTo(FillWriter.Outcome.APPLIED);
        assertThat(fills.apply(fill)).isEqualTo(FillWriter.Outcome.ALREADY_APPLIED); // Kafka redelivery

        assertThat(orders.findById(order.orderId(), true)).get()
                .extracting(Order::status).isEqualTo(OrderStatus.FILLED);
        assertThat(orders.findOpenOrders(accountId)).isEmpty();             // GSI2 keys were REMOVEd
        assertThat(orders.findWithTrades(order.orderId())).get()
                .satisfies(owt -> assertThat(owt.trades()).hasSize(1));
    }

    @Test
    void optimisticLockRejectsAStaleWriter() {
        Order order = limitBuy("1", "10.00", clock.instant());
        orders.createIfAbsent(order);
        var key = Key.builder().partitionValue(Keys.orderPk(order.orderId())).sortValue(Keys.ORDER_SK).build();

        OrderItem writerA = orderTable.getItem(r -> r.key(key).consistentRead(true));
        OrderItem writerB = orderTable.getItem(r -> r.key(key).consistentRead(true)); // same version as A

        writerA.setStatus(OrderStatus.VALIDATED);
        orderTable.updateItem(writerA);                                     // version n -> n+1

        writerB.setStatus(OrderStatus.REJECTED);
        assertThatThrownBy(() -> orderTable.updateItem(writerB))            // still holds version n
                .isInstanceOf(ConditionalCheckFailedException.class);
    }

    @Test
    void cancelIsConditionalOnTheCurrentStatus() {
        Order order = limitBuy("1", "10.00", clock.instant());
        orders.createIfAbsent(order);

        assertThat(orders.cancel(order.orderId())).isEqualTo(new OrderRepository.CancelResult.Cancelled(order.orderId()));
        assertThat(orders.cancel(order.orderId()))
                .isEqualTo(new OrderRepository.CancelResult.NotCancellable(order.orderId(), OrderStatus.CANCELLED));
        assertThat(orders.cancel("does-not-exist"))
                .isEqualTo(new OrderRepository.CancelResult.NotFound("does-not-exist"));
    }

    @Test
    void paginatesOrdersNewestFirstWithAnOpaqueCursor() {
        Instant start = clock.instant();
        IntStream.range(0, 25).forEach(i -> orders.createIfAbsent(limitBuy("1", "1.00", start.plus(i, ChronoUnit.MINUTES))));

        var seen = new HashSet<String>();
        Instant previous = Instant.MAX;
        String cursor = null;
        int pages = 0;
        do {
            var page = orders.findByAccount(accountId, start, start.plus(1, ChronoUnit.DAYS), 10, cursor);
            for (Order o : page.orders()) {
                assertThat(o.createdAt()).isBefore(previous);              // strictly descending
                previous = o.createdAt();
                seen.add(o.orderId());
            }
            cursor = page.nextCursor().orElse(null);
            pages++;
        } while (cursor != null);

        assertThat(seen).hasSize(25);
        assertThat(pages).isBetween(3, 4); // the last page may come back empty with no cursor, or full with one
    }

    // ------------------------------------------------------------------ helpers

    private Order limitBuy(String qty, String limit, Instant createdAt) {
        return new Order(UUID.randomUUID().toString(), accountId, "US0378331005", Side.BUY, OrderType.LIMIT,
                new BigDecimal(qty), Money.of(limit, "EUR"), OrderStatus.NEW, BigDecimal.ZERO, createdAt);
    }

    private BigDecimal cash(String attribute) {
        var item = client.getItem(g -> g.tableName(Keys.TABLE).consistentRead(true).key(Map.of(
                "PK", AttributeValue.fromS(Keys.accountPk(accountId)),
                "SK", AttributeValue.fromS(Keys.cashSk("EUR"))))).item();
        return new BigDecimal(item.get(attribute).n());
    }

    private static KeySchemaElement key(String name, KeyType type) {
        return KeySchemaElement.builder().attributeName(name).keyType(type).build();
    }

    private static GlobalSecondaryIndex gsi(String name, String pk, String sk, ProjectionType projection) {
        return GlobalSecondaryIndex.builder()
                .indexName(name)
                .keySchema(key(pk, KeyType.HASH), key(sk, KeyType.RANGE))
                .projection(projection == ProjectionType.INCLUDE
                        ? Projection.builder().projectionType(projection).nonKeyAttributes(GSI2_ATTRIBUTES).build()
                        : Projection.builder().projectionType(projection).build())
                .build();
    }
}
