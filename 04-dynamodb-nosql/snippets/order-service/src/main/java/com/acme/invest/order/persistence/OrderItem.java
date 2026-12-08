package com.acme.invest.order.persistence;

import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderStatus;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;
import software.amazon.awssdk.enhanced.dynamodb.extensions.annotations.DynamoDbVersionAttribute;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbAttribute;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondaryPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondarySortKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSortKey;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Currency;

/**
 * Persistence model of an order in the single table (mutable bean mapping).
 *
 * Why a bean here and a record for positions? To show both mappings the Enhanced Client supports:
 *  - @DynamoDbBean: public no-arg constructor + getters/setters. Verbose, but works with the
 *    VersionedRecordExtension (optimistic locking) with zero extra code.
 *  - @DynamoDbImmutable: immutable class or Java record with a builder (see PositionItem).
 *
 * The item lives at PK=ORDER#orderId, SK=ORDER and is projected into:
 *  GSI1  ACCT#accountId / ORDER#createdAt#orderId    -> "orders of an account, newest first"
 *  GSI2  ACCT#accountId / OPEN#createdAt#orderId     -> only while open (sparse)
 *  GSI3  OPEN#tradeDate#shard / orderId              -> only while open (sparse, end-of-day sweep)
 */
@DynamoDbBean
public class OrderItem {

    private String pk;
    private String sk;
    private String gsi1pk;
    private String gsi1sk;
    private String gsi2pk;
    private String gsi2sk;
    private String gsi3pk;
    private String gsi3sk;
    private String entityType;
    private String orderId;
    private String accountId;
    private String isin;
    private Side side;                 // enums are stored as their name() by the default converter
    private OrderType type;
    private BigDecimal quantity;       // stored as DynamoDB Number (N), exact decimal
    private BigDecimal filledQuantity;
    private BigDecimal limitPrice;
    private String currency;
    private OrderStatus status;
    private Instant createdAt;         // not a key attribute, so the default ISO converter is fine
    private Instant updatedAt;
    private Long version;

    public OrderItem() {
        // required by the bean introspector
    }

    public static OrderItem from(Order order) {
        var item = new OrderItem();
        item.setPk(Keys.orderPk(order.orderId()));
        item.setSk(Keys.ORDER_SK);
        item.setEntityType("ORDER");
        item.setOrderId(order.orderId());
        item.setAccountId(order.accountId());
        item.setIsin(order.isin());
        item.setSide(order.side());
        item.setType(order.type());
        item.setQuantity(order.quantity());
        item.setFilledQuantity(order.filledQuantity());
        if (order.limitPrice() != null) {
            item.setLimitPrice(order.limitPrice().amount());
            item.setCurrency(order.limitPrice().currency().getCurrencyCode());
        }
        item.setStatus(order.status());
        item.setCreatedAt(order.createdAt());
        item.setUpdatedAt(order.createdAt());
        item.setGsi1pk(Keys.accountPk(order.accountId()));
        item.setGsi1sk(Keys.orderTimelineSk(order.createdAt(), order.orderId()));
        item.refreshOpenOrderKeys();
        return item;
    }

    /**
     * Sparse index maintenance: set the GSI2/GSI3 keys while open, null them when terminal.
     * With updateItem the Enhanced Client REMOVES attributes that are null (ignoreNulls defaults to
     * false), so a terminal order disappears from both open-order indexes automatically.
     */
    public void refreshOpenOrderKeys() {
        if (status != null && status.isOpen()) {
            LocalDate tradeDate = LocalDate.ofInstant(createdAt, ZoneOffset.UTC); // simplification: venue calendar in real life
            gsi2pk = Keys.accountPk(accountId);
            gsi2sk = Keys.openOrderSk(createdAt, orderId);
            gsi3pk = Keys.openOrderShardPk(tradeDate, orderId);
            gsi3sk = orderId;
        } else {
            gsi2pk = null;
            gsi2sk = null;
            gsi3pk = null;
            gsi3sk = null;
        }
    }

    public Order toDomain() {
        Money limit = limitPrice == null ? null : new Money(limitPrice, Currency.getInstance(currency));
        return new Order(orderId, accountId, isin, side, type, quantity, limit, status, filledQuantity, createdAt);
    }

    // ---------- keys ----------

    @DynamoDbPartitionKey
    @DynamoDbAttribute("PK")
    public String getPk() { return pk; }
    public void setPk(String pk) { this.pk = pk; }

    @DynamoDbSortKey
    @DynamoDbAttribute("SK")
    public String getSk() { return sk; }
    public void setSk(String sk) { this.sk = sk; }

    @DynamoDbSecondaryPartitionKey(indexNames = Keys.GSI1)
    @DynamoDbAttribute("GSI1PK")
    public String getGsi1pk() { return gsi1pk; }
    public void setGsi1pk(String gsi1pk) { this.gsi1pk = gsi1pk; }

    @DynamoDbSecondarySortKey(indexNames = Keys.GSI1)
    @DynamoDbAttribute("GSI1SK")
    public String getGsi1sk() { return gsi1sk; }
    public void setGsi1sk(String gsi1sk) { this.gsi1sk = gsi1sk; }

    @DynamoDbSecondaryPartitionKey(indexNames = Keys.GSI2)
    @DynamoDbAttribute("GSI2PK")
    public String getGsi2pk() { return gsi2pk; }
    public void setGsi2pk(String gsi2pk) { this.gsi2pk = gsi2pk; }

    @DynamoDbSecondarySortKey(indexNames = Keys.GSI2)
    @DynamoDbAttribute("GSI2SK")
    public String getGsi2sk() { return gsi2sk; }
    public void setGsi2sk(String gsi2sk) { this.gsi2sk = gsi2sk; }

    @DynamoDbSecondaryPartitionKey(indexNames = Keys.GSI3)
    @DynamoDbAttribute("GSI3PK")
    public String getGsi3pk() { return gsi3pk; }
    public void setGsi3pk(String gsi3pk) { this.gsi3pk = gsi3pk; }

    @DynamoDbSecondarySortKey(indexNames = Keys.GSI3)
    @DynamoDbAttribute("GSI3SK")
    public String getGsi3sk() { return gsi3sk; }
    public void setGsi3sk(String gsi3sk) { this.gsi3sk = gsi3sk; }

    // ---------- optimistic locking ----------

    /** VersionedRecordExtension (loaded by default) adds "version = :expected" to every put/update. */
    @DynamoDbVersionAttribute
    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }

    // ---------- plain attributes ----------

    public String getEntityType() { return entityType; }
    public void setEntityType(String entityType) { this.entityType = entityType; }
    public String getOrderId() { return orderId; }
    public void setOrderId(String orderId) { this.orderId = orderId; }
    public String getAccountId() { return accountId; }
    public void setAccountId(String accountId) { this.accountId = accountId; }
    public String getIsin() { return isin; }
    public void setIsin(String isin) { this.isin = isin; }
    public Side getSide() { return side; }
    public void setSide(Side side) { this.side = side; }
    public OrderType getType() { return type; }
    public void setType(OrderType type) { this.type = type; }
    public BigDecimal getQuantity() { return quantity; }
    public void setQuantity(BigDecimal quantity) { this.quantity = quantity; }
    public BigDecimal getFilledQuantity() { return filledQuantity; }
    public void setFilledQuantity(BigDecimal filledQuantity) { this.filledQuantity = filledQuantity; }
    public BigDecimal getLimitPrice() { return limitPrice; }
    public void setLimitPrice(BigDecimal limitPrice) { this.limitPrice = limitPrice; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public OrderStatus getStatus() { return status; }
    public void setStatus(OrderStatus status) { this.status = status; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
