package com.acme.invest.order.adapter.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;

/** JPA mapping kept separate from the immutable domain Order (mapping code omitted for brevity). */
@Entity
@Table(name = "orders")
public class OrderEntity {

    @Id
    @Column(name = "order_id")
    private String orderId;
    @Column(name = "account_id", nullable = false)
    private String accountId;
    @Column(nullable = false, columnDefinition = "char(12)")
    private String isin;
    @Column(nullable = false)
    private String side;
    @Column(name = "order_type", nullable = false)
    private String orderType;
    @Column(nullable = false, precision = 19, scale = 6)
    private BigDecimal quantity;
    @Column(name = "filled_quantity", nullable = false, precision = 19, scale = 6)
    private BigDecimal filledQuantity;
    @Column(name = "limit_price", precision = 19, scale = 4)
    private BigDecimal limitPrice;
    @Column(columnDefinition = "char(3)")
    private String currency;
    @Column(nullable = false)
    private String status;
    @Column(name = "time_in_force", nullable = false)
    private String timeInForce = "DAY";
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Version
    private long version; // optimistic locking: concurrent updates of the same order fail fast

    protected OrderEntity() {} // for JPA

    public OrderEntity(String orderId, String accountId, String isin, String side, String orderType,
                       BigDecimal quantity, BigDecimal limitPrice, String currency, String status, Instant createdAt) {
        this.orderId = orderId;
        this.accountId = accountId;
        this.isin = isin;
        this.side = side;
        this.orderType = orderType;
        this.quantity = quantity;
        this.filledQuantity = BigDecimal.ZERO;
        this.limitPrice = limitPrice;
        this.currency = currency;
        this.status = status;
        this.createdAt = createdAt;
    }

    public String getOrderId()            { return orderId; }
    public String getAccountId()          { return accountId; }
    public BigDecimal getQuantity()       { return quantity; }
    public BigDecimal getFilledQuantity() { return filledQuantity; }
    public BigDecimal getLimitPrice()     { return limitPrice; }
    public String getStatus()             { return status; }
    public Instant getCreatedAt()         { return createdAt; }
    public long getVersion()              { return version; }

    public void setStatus(String status)                   { this.status = status; }
    public void setFilledQuantity(BigDecimal filled)       { this.filledQuantity = filled; }
}
