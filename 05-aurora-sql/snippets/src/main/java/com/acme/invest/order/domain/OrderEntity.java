package com.acme.invest.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

/**
 * JPA mapping of the "orders" table (schema owned by Flyway, Hibernate only validates it).
 *
 * Choices worth defending in an interview:
 *  - Application-assigned UUID id: the id exists before the INSERT, so it can be returned to the
 *    client, put in the outbox event and used in equals/hashCode from construction onwards.
 *    No IDENTITY column, which would also disable JDBC batch inserts in Hibernate.
 *  - {@code Long version} (wrapper, not primitive): null means "new" for Spring Data's
 *    isNew() check, so save() calls persist() instead of merge() (merge = extra SELECT).
 *  - No @ManyToOne to Account/Instrument: other aggregates are referenced by id. That avoids
 *    accidental lazy loading, N+1 and giant object graphs; joins happen in queries when needed.
 *  - Not final, no final methods: Hibernate needs to subclass it for lazy proxies.
 */
@Entity
@Table(name = "orders")
public class OrderEntity {

    @Id
    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID accountId;

    @Column(name = "instrument_id", nullable = false, updatable = false)
    private UUID instrumentId;

    @Column(name = "client_ref", nullable = false, updatable = false)
    private String clientRef;

    @Enumerated(EnumType.STRING)       // never ORDINAL: reordering the enum would corrupt data
    @Column(name = "side", nullable = false, updatable = false)
    private OrderSide side;

    @Enumerated(EnumType.STRING)
    @Column(name = "order_type", nullable = false, updatable = false)
    private OrderType type;

    @Enumerated(EnumType.STRING)
    @Column(name = "time_in_force", nullable = false, updatable = false)
    private TimeInForce timeInForce;

    @Column(name = "quantity", nullable = false, precision = 20, scale = 8)
    private BigDecimal quantity;

    @Column(name = "limit_price", precision = 19, scale = 6)
    private BigDecimal limitPrice;

    @JdbcTypeCode(SqlTypes.CHAR)       // column is CHAR(3); default String mapping is VARCHAR
    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "reserved_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal reservedAmount;

    @Column(name = "filled_quantity", nullable = false, precision = 20, scale = 8)
    private BigDecimal filledQuantity;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private OrderStatus status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;         // Instant <-> TIMESTAMPTZ: an absolute point in time

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * Optimistic lock. Hibernate adds "AND version = ?" to every UPDATE and increments it;
     * 0 rows updated -> OptimisticLockException (Spring: ObjectOptimisticLockingFailureException).
     */
    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected OrderEntity() {
        // for JPA only
    }

    private OrderEntity(UUID orderId, UUID accountId, UUID instrumentId, String clientRef,
                        OrderSide side, OrderType type, TimeInForce timeInForce,
                        BigDecimal quantity, BigDecimal limitPrice, String currency, Instant now) {
        this.orderId = Objects.requireNonNull(orderId);
        this.accountId = Objects.requireNonNull(accountId);
        this.instrumentId = Objects.requireNonNull(instrumentId);
        this.clientRef = Objects.requireNonNull(clientRef);
        this.side = Objects.requireNonNull(side);
        this.type = Objects.requireNonNull(type);
        this.timeInForce = Objects.requireNonNull(timeInForce);
        this.quantity = Objects.requireNonNull(quantity);
        this.limitPrice = limitPrice;
        this.currency = Objects.requireNonNull(currency);
        this.reservedAmount = BigDecimal.ZERO;
        this.filledQuantity = BigDecimal.ZERO;
        this.status = OrderStatus.NEW;
        // PostgreSQL stores microseconds; truncate so the in-memory value equals the stored one
        // (otherwise keyset cursors built from a freshly saved entity can skip/duplicate rows).
        this.createdAt = now.truncatedTo(ChronoUnit.MICROS);
        this.updatedAt = this.createdAt;
    }

    public static OrderEntity newLimitOrder(UUID orderId, UUID accountId, UUID instrumentId,
                                            String clientRef, OrderSide side, BigDecimal quantity,
                                            BigDecimal limitPrice, String currency, Instant now) {
        if (quantity.signum() <= 0) throw new IllegalArgumentException("quantity must be > 0");
        if (limitPrice == null || limitPrice.signum() <= 0) throw new IllegalArgumentException("limit price must be > 0");
        return new OrderEntity(orderId, accountId, instrumentId, clientRef, side, OrderType.LIMIT,
                TimeInForce.DAY, quantity, limitPrice, currency, now);
    }

    /** Behaviour lives on the entity; the state machine is enforced here AND by the DB CHECK. */
    public void transitionTo(OrderStatus next, Instant now) {
        if (!status.canTransitionTo(next)) {
            throw new IllegalStateException("Illegal transition %s -> %s for order %s".formatted(status, next, orderId));
        }
        this.status = next;
        this.updatedAt = now;
    }

    public void recordReservation(BigDecimal amount) {
        this.reservedAmount = amount;
    }

    public void applyFill(BigDecimal fillQty, Instant now) {
        var newFilled = filledQuantity.add(fillQty);
        if (newFilled.compareTo(quantity) > 0) {                // compareTo, never equals, for BigDecimal
            throw new IllegalStateException("Overfill on order " + orderId);
        }
        this.filledQuantity = newFilled;
        transitionTo(newFilled.compareTo(quantity) == 0 ? OrderStatus.FILLED : OrderStatus.PARTIALLY_FILLED, now);
    }

    // equals/hashCode on the business identity that never changes (the assigned UUID).
    // instanceof (not getClass()) so a Hibernate proxy subclass equals the real entity;
    // getter (not field) because an uninitialised proxy's fields are null.
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof OrderEntity other)) return false;
        return orderId.equals(other.getOrderId());
    }

    @Override
    public int hashCode() {
        return orderId.hashCode();
    }

    @Override
    public String toString() {
        // No lazy associations here: toString() must never trigger a query.
        return "OrderEntity[%s, %s %s, status=%s, v=%s]".formatted(orderId, side, quantity, status, version);
    }

    public UUID getOrderId() { return orderId; }
    public UUID getAccountId() { return accountId; }
    public UUID getInstrumentId() { return instrumentId; }
    public String getClientRef() { return clientRef; }
    public OrderSide getSide() { return side; }
    public OrderType getType() { return type; }
    public TimeInForce getTimeInForce() { return timeInForce; }
    public BigDecimal getQuantity() { return quantity; }
    public BigDecimal getLimitPrice() { return limitPrice; }
    public String getCurrency() { return currency; }
    public BigDecimal getReservedAmount() { return reservedAmount; }
    public BigDecimal getFilledQuantity() { return filledQuantity; }
    public OrderStatus getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getVersion() { return version; }
}
