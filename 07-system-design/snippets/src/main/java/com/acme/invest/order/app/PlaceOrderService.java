package com.acme.invest.order.app;

import com.acme.invest.common.events.EventEnvelope;
import com.acme.invest.order.domain.Order;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Idempotent order placement in ONE local transaction:
 *   1. claim the idempotency key (INSERT ... ON CONFLICT DO NOTHING)
 *   2. if already claimed -> compare request hash -> replay the stored order
 *   3. otherwise synchronous pre-checks on local data only (market open, advisory buying power)
 *   4. insert the order (NEW) + the OrderPlaced event into the outbox
 *
 * Why this is safe under concurrency: in PostgreSQL a second transaction inserting the same primary
 * key blocks on the first one's uncommitted row. If the first commits, the second gets "0 rows
 * inserted" and replays; if the first rolls back, the second proceeds as the owner. So there is no
 * "in progress" state to expose and no 409 path is needed with this design.
 *
 * Why no remote call inside the transaction: holding a DB connection + row locks while waiting on
 * the network is how connection pools get exhausted at market open. Cash is reserved
 * asynchronously by portfolio-service (saga step), driven by the outbox event.
 */
@Service
public class PlaceOrderService {

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final MarketCalendar marketCalendar;
    private final Clock clock;

    public PlaceOrderService(JdbcClient jdbc, TransactionTemplate tx, ObjectMapper json,
                             MarketCalendar marketCalendar, Clock clock) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.json = json;
        this.marketCalendar = marketCalendar;
        this.clock = clock;
    }

    public record PlaceOrderCommand(UUID accountId, String idempotencyKey, String isin, Order.Side side,
                                    Order.OrderType type, BigDecimal quantity, BigDecimal limitPrice,
                                    String priceCurrency, String timeInForce) {}

    public record PlaceOrderResult(Order order, boolean replayed) {}

    /** Narrow port so the service does not care where trading hours come from. */
    public interface MarketCalendar {
        /** e.g. "is the primary venue of this ISIN accepting orders now (incl. pre-open queueing policy)?" */
        boolean acceptsOrders(String isin, Instant now);
    }

    public PlaceOrderResult place(PlaceOrderCommand cmd) {
        String requestHash = sha256(canonical(cmd));
        Instant now = clock.instant();
        UUID newOrderId = UUID.randomUUID();

        return tx.execute(status -> {
            int claimed = jdbc.sql("""
                    INSERT INTO idempotency_keys (account_id, idempotency_key, request_hash, order_id, created_at)
                    VALUES (:accountId, :key, :hash, :orderId, :now)
                    ON CONFLICT (account_id, idempotency_key) DO NOTHING
                    """)
                    .param("accountId", cmd.accountId())
                    .param("key", cmd.idempotencyKey())
                    .param("hash", requestHash)
                    .param("orderId", newOrderId)
                    .param("now", Timestamp.from(now))
                    .update();

            if (claimed == 0) {
                return replay(cmd, requestHash);
            }

            // --- Pre-checks on local data. Throwing rolls back the key claim: nothing happened. ---
            if (!marketCalendar.acceptsOrders(cmd.isin(), now)) {
                throw new BusinessRejection("MARKET_CLOSED", "Market for %s is not accepting orders".formatted(cmd.isin()));
            }
            if (cmd.side() == Order.Side.BUY && cmd.type() == Order.OrderType.LIMIT) {
                // Advisory only: the read model may lag by a few hundred ms. The authoritative check
                // is the reservation in portfolio-service; this just gives instant feedback in the common case.
                // Only checked when the account holds cash in the price currency: cross-currency checks need
                // FX + buffer and are left to portfolio-service (empty Optional = skip the pre-check).
                BigDecimal needed = cmd.quantity().multiply(cmd.limitPrice());
                Optional<BigDecimal> available = availableBuyingPower(cmd.accountId(), cmd.priceCurrency());
                if (available.isPresent() && available.get().compareTo(needed) < 0) {
                    throw new BusinessRejection("INSUFFICIENT_BUYING_POWER", "Not enough buying power");
                }
            }

            Order order = Order.placed(newOrderId, cmd.accountId(), cmd.isin(), cmd.side(), cmd.type(),
                    cmd.quantity(), cmd.limitPrice(), now);
            insertOrder(order, cmd);
            insertOutbox(order, cmd, now);
            return new PlaceOrderResult(order, false);
        });
    }

    private PlaceOrderResult replay(PlaceOrderCommand cmd, String requestHash) {
        var stored = jdbc.sql("""
                SELECT request_hash, order_id FROM idempotency_keys
                WHERE account_id = :accountId AND idempotency_key = :key
                """)
                .param("accountId", cmd.accountId())
                .param("key", cmd.idempotencyKey())
                .query((rs, i) -> Map.entry(rs.getString("request_hash"), rs.getObject("order_id", UUID.class)))
                .single();
        if (!stored.getKey().equals(requestHash)) {
            throw new IdempotencyKeyReusedException(cmd.idempotencyKey());
        }
        // Return the CURRENT state of the original order (it may have progressed since): the client
        // asked "did my order get placed?" and the honest answer includes its latest status.
        return new PlaceOrderResult(loadOrder(stored.getValue()), true);
    }

    private Optional<BigDecimal> availableBuyingPower(UUID accountId, String currency) {
        return jdbc.sql("SELECT available FROM buying_power_view WHERE account_id = :a AND currency = :c")
                .param("a", accountId)
                .param("c", currency)
                .query(BigDecimal.class)
                .optional();
    }

    private void insertOrder(Order o, PlaceOrderCommand cmd) {
        jdbc.sql("""
                INSERT INTO orders (order_id, account_id, isin, side, order_type, time_in_force, quantity,
                                    limit_price, price_currency, status, filled_quantity, version, created_at, updated_at)
                VALUES (:id, :account, :isin, :side, :type, :tif, :qty, :limit, :ccy, :status, 0, 0, :now, :now)
                """)
                .param("id", o.orderId())
                .param("account", o.accountId())
                .param("isin", o.isin())
                .param("side", o.side().name())
                .param("type", o.type().name())
                .param("tif", cmd.timeInForce())
                .param("qty", o.quantity())
                .param("limit", o.limitPrice())
                .param("ccy", cmd.priceCurrency())
                .param("status", o.status().name())
                .param("now", Timestamp.from(o.createdAt()))
                .update();
    }

    private void insertOutbox(Order o, PlaceOrderCommand cmd, Instant now) {
        record OrderPlaced(UUID orderId, UUID accountId, String isin, String side, String type,
                           BigDecimal quantity, BigDecimal limitPrice, String priceCurrency, String timeInForce) {}

        var envelope = EventEnvelope.first("OrderPlaced", 1, "order-service", "Order",
                o.orderId().toString(), o.version(), now, null,
                new OrderPlaced(o.orderId(), o.accountId(), o.isin(), o.side().name(), o.type().name(),
                        o.quantity(), o.limitPrice(), cmd.priceCurrency(), cmd.timeInForce()));
        try {
            jdbc.sql("""
                    INSERT INTO outbox (event_id, aggregate_type, aggregate_id, event_type, payload, created_at)
                    VALUES (:eventId, 'Order', :aggId, :type, CAST(:payload AS jsonb), :now)
                    """)
                    .param("eventId", envelope.eventId())
                    .param("aggId", envelope.aggregateId())
                    .param("type", envelope.eventType())
                    .param("payload", json.writeValueAsString(envelope))
                    .param("now", Timestamp.from(now))
                    .update();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialise OrderPlaced", e); // rolls back the whole placement
        }
    }

    private Order loadOrder(UUID orderId) {
        return jdbc.sql("SELECT * FROM orders WHERE order_id = :id")
                .param("id", orderId)
                .query((rs, i) -> new Order(
                        rs.getObject("order_id", UUID.class),
                        rs.getObject("account_id", UUID.class),
                        rs.getString("isin"),
                        Order.Side.valueOf(rs.getString("side")),
                        Order.OrderType.valueOf(rs.getString("order_type")),
                        rs.getBigDecimal("quantity"),
                        rs.getBigDecimal("limit_price"),
                        com.acme.invest.order.domain.OrderStatus.valueOf(rs.getString("status")),
                        rs.getBigDecimal("filled_quantity"),
                        rs.getBigDecimal("avg_fill_price"),
                        rs.getString("reject_reason"),
                        rs.getLong("version"),
                        rs.getTimestamp("created_at").toInstant()))
                .single();
    }

    /** Canonical form: fixed field order, BigDecimal stripped of trailing zeros so "2.50" == "2.5". */
    private static String canonical(PlaceOrderCommand c) {
        return String.join("|", c.isin(), c.side().name(), c.type().name(),
                c.quantity().stripTrailingZeros().toPlainString(),
                c.limitPrice() == null ? "" : c.limitPrice().stripTrailingZeros().toPlainString(),
                c.priceCurrency(), c.timeInForce());
    }

    private static String sha256(String s) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is mandatory in every JDK", e);
        }
    }

    public static final class IdempotencyKeyReusedException extends RuntimeException {
        public IdempotencyKeyReusedException(String key) {
            super("Idempotency-Key '%s' was already used with a different request body".formatted(key));
        }
    }

    public static final class BusinessRejection extends RuntimeException {
        private final String code;

        public BusinessRejection(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
