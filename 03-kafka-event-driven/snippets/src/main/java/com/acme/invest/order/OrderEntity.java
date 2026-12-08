package com.acme.invest.order;

import com.acme.invest.order.events.OrderEvent.OrderType;
import com.acme.invest.order.events.OrderEvent.Side;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Minimal order aggregate, just enough to show outbox + saga. */
@Entity
@Table(name = "orders")
public class OrderEntity {

    public enum Status { NEW, VALIDATED, ROUTED, PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED }

    @Id
    @Column(name = "order_id")
    private UUID orderId;

    @Column(name = "account_id", nullable = false)
    private UUID accountId;

    @Column(nullable = false)
    private String isin;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Side side;

    @Enumerated(EnumType.STRING)
    @Column(name = "order_type", nullable = false)
    private OrderType orderType;

    @Column(nullable = false)
    private BigDecimal quantity;

    @Column(name = "limit_price")
    private BigDecimal limitPrice;

    @Column(nullable = false)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Version                      // optimistic lock; also used as aggregate_version in the outbox
    private long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected OrderEntity() {
    }

    public OrderEntity(UUID orderId, UUID accountId, String isin, Side side, OrderType orderType,
                       BigDecimal quantity, BigDecimal limitPrice, String currency, Instant createdAt) {
        this.orderId = orderId;
        this.accountId = accountId;
        this.isin = isin;
        this.side = side;
        this.orderType = orderType;
        this.quantity = quantity;
        this.limitPrice = limitPrice;
        this.currency = currency;
        this.status = Status.NEW;
        this.createdAt = createdAt;
    }

    public void transitionTo(Status next) {
        // Real code validates the state machine (e.g. FILLED is terminal); kept short here.
        if (status == Status.FILLED || status == Status.CANCELLED || status == Status.REJECTED) {
            throw new IllegalStateException("Order " + orderId + " is already terminal: " + status);
        }
        this.status = next;
    }

    public UUID getOrderId() { return orderId; }
    public UUID getAccountId() { return accountId; }
    public String getIsin() { return isin; }
    public Side getSide() { return side; }
    public OrderType getOrderType() { return orderType; }
    public BigDecimal getQuantity() { return quantity; }
    public BigDecimal getLimitPrice() { return limitPrice; }
    public String getCurrency() { return currency; }
    public Status getStatus() { return status; }
    public long getVersion() { return version; }
}
