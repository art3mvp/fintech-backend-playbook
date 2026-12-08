package com.acme.invest.order.config;

import com.acme.invest.order.persistence.AccountOverviewReader;
import com.acme.invest.order.persistence.FillWriter;
import com.acme.invest.order.persistence.Keys;
import com.acme.invest.order.persistence.OrderItem;
import com.acme.invest.order.persistence.OrderPlacementWriter;
import com.acme.invest.order.persistence.OrderRepository;
import com.acme.invest.order.persistence.PageCursor;
import com.acme.invest.order.persistence.PositionItem;
import com.acme.invest.order.persistence.PositionRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;

/**
 * Wiring. Notes:
 *  - One DynamoDbClient per application (it owns an HTTP connection pool); never one per request.
 *  - TableSchema.fromBean / fromImmutableClass introspect via reflection: build them ONCE (static or
 *    singleton bean); creating them per call is a well-known latency trap.
 *  - Credentials come from the default provider chain (IRSA / ECS task role / Lambda role).
 *  - Timeouts: apiCallAttemptTimeout bounds one HTTP attempt; apiCallTimeout bounds all SDK retries.
 */
@Configuration(proxyBeanMethods = false)
public class DynamoDbConfig {

    static final TableSchema<OrderItem> ORDER_SCHEMA = TableSchema.fromBean(OrderItem.class);
    static final TableSchema<PositionItem> POSITION_SCHEMA = TableSchema.fromImmutableClass(PositionItem.class);

    @Bean
    DynamoDbClient dynamoDbClient(@Value("${acme.aws.region:eu-west-1}") String region,
                                  @Value("${acme.dynamodb.endpoint:}") String endpoint) {
        var builder = DynamoDbClient.builder()
                .region(Region.of(region))
                .overrideConfiguration(o -> o
                        .apiCallAttemptTimeout(Duration.ofMillis(800))
                        .apiCallTimeout(Duration.ofSeconds(3)));
        if (!endpoint.isBlank()) {
            builder.endpointOverride(URI.create(endpoint)); // DynamoDB Local / LocalStack in tests
        }
        return builder.build();
    }

    @Bean
    DynamoDbEnhancedClient dynamoDbEnhancedClient(DynamoDbClient client) {
        // No .extensions(...) call: keeps the default VersionedRecordExtension + AtomicCounterExtension.
        // Passing your own extensions REPLACES the defaults, silently disabling optimistic locking.
        return DynamoDbEnhancedClient.builder().dynamoDbClient(client).build();
    }

    @Bean
    DynamoDbTable<OrderItem> orderTable(DynamoDbEnhancedClient enhanced) {
        return enhanced.table(Keys.TABLE, ORDER_SCHEMA);
    }

    @Bean
    DynamoDbTable<PositionItem> positionTable(DynamoDbEnhancedClient enhanced) {
        return enhanced.table(Keys.TABLE, POSITION_SCHEMA);   // same physical table, different mapped view
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    PageCursor pageCursor(@Value("${acme.cursor.hmac-key}") String key) {
        return new PageCursor(key.getBytes(StandardCharsets.UTF_8)); // from Secrets Manager / SSM, not from git
    }

    @Bean
    OrderRepository orderRepository(DynamoDbTable<OrderItem> orderTable, DynamoDbClient client,
                                    PageCursor cursors, Clock clock) {
        return new OrderRepository(orderTable, client, cursors, clock);
    }

    @Bean
    PositionRepository positionRepository(DynamoDbEnhancedClient enhanced, DynamoDbTable<PositionItem> positionTable) {
        return new PositionRepository(enhanced, positionTable);
    }

    @Bean
    OrderPlacementWriter orderPlacementWriter(DynamoDbClient client, Clock clock) {
        return new OrderPlacementWriter(client, ORDER_SCHEMA, clock);
    }

    @Bean
    FillWriter fillWriter(DynamoDbClient client, OrderRepository orders, Clock clock) {
        return new FillWriter(client, orders, clock);
    }

    @Bean
    AccountOverviewReader accountOverviewReader(DynamoDbClient client) {
        return new AccountOverviewReader(client);
    }
}
