package com.acme.invest.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.UUID;

/**
 * JPA entity. A class, not a record: JPA needs a no-arg constructor, mutable state for dirty
 * checking and (for lazy associations) subclassing by the provider. Records are used for DTOs/events.
 */
@Entity
@Table(name = "orders")
public class Order {

    @Id
    private UUID orderId;                       // assigned by us, not by the DB: lets us build events before flush

    @Column(nullable = false)
    private UUID accountId;

    @Column(nullable = false, length = 12)
    private String isin;

    @Enumerated(EnumType.STRING)                // STRING, never ORDINAL: reordering the enum must not corrupt data
    @Column(nullable = false, length = 4)
    private Side side;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 6)
    private OrderType type;

    @Column(nullable = false, precision = 19, scale = 6)
    private BigDecimal quantity;

    @Column(precision = 19, scale = 6)
    private BigDecimal limitPrice;              // null for MARKET orders

    @Column(nullable = false, length = 3)
    private Currency currency;                  // Hibernate maps java.util.Currency to its ISO code

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private OrderStatus status;

    @Column(nullable = false, precision = 19, scale = 6)
    private BigDecimal filledQuantity;

    @Column(nullable = false)
    private Instant createdAt;

    // Optimistic locking: concurrent cancel vs fill -> one of them fails.
    // Wrapper type on purpose: with an app-assigned id, Spring Data decides "new vs existing" from a null
    // @Version. With a primitive long it falls back to "id == null?", sees our UUID, and save() does
    // em.merge() = an extra SELECT before every INSERT.
    @Version
    private Long version;

    protected Order() {
        // for JPA
    }

    public static Order newOrder(UUID accountId, String isin, Side side, OrderType type,
                                 BigDecimal quantity, BigDecimal limitPrice, Currency currency, Instant now) {
        var order = new Order();
        order.orderId = UUID.randomUUID();
        order.accountId = accountId;
        order.isin = isin;
        order.side = side;
        order.type = type;
        order.quantity = quantity;
        order.limitPrice = limitPrice;
        order.currency = currency;
        order.status = OrderStatus.NEW;
        order.filledQuantity = BigDecimal.ZERO;
        order.createdAt = now;
        return order;
    }

    public void transitionTo(OrderStatus next) {
        if (!status.canTransitionTo(next)) {
            throw new IllegalStateException("Order %s cannot go from %s to %s".formatted(orderId, status, next));
        }
        status = next;
    }

    /** Applies a fill; the lifecycle state is derived from the cumulative filled quantity. */
    public void applyFill(BigDecimal fillQuantity) {
        var newFilled = filledQuantity.add(fillQuantity);
        if (newFilled.compareTo(quantity) > 0) {
            throw new IllegalStateException("Overfill on order " + orderId);
        }
        filledQuantity = newFilled;
        transitionTo(newFilled.compareTo(quantity) == 0 ? OrderStatus.FILLED : OrderStatus.PARTIALLY_FILLED);
    }

    public UUID getOrderId() { return orderId; }
    public UUID getAccountId() { return accountId; }
    public String getIsin() { return isin; }
    public Side getSide() { return side; }
    public OrderType getType() { return type; }
    public BigDecimal getQuantity() { return quantity; }
    public BigDecimal getLimitPrice() { return limitPrice; }
    public Currency getCurrency() { return currency; }
    public OrderStatus getStatus() { return status; }
    public BigDecimal getFilledQuantity() { return filledQuantity; }
    public Instant getCreatedAt() { return createdAt; }
    public Long getVersion() { return version; }
}
