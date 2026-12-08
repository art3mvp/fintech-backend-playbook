package com.acme.invest.order.saga;

import com.acme.invest.common.money.Money;
import com.acme.invest.order.events.OrderEvent.Side;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Commands sent by the PlaceOrder saga orchestrator and the replies it expects.
 *
 * <p>Topics: {@code portfolio.commands.v1} (key = accountId: one account's cash is mutated serially),
 * {@code execution.commands.v1} (key = orderId) and {@code order-saga.replies.v1} (key = orderId:
 * all replies of one saga are processed in order by one consumer thread).
 *
 * <p>Commands are named in the imperative ("ReserveCash"), events/replies in the past tense
 * ("CashReserved"). A command has exactly one intended handler; an event has zero..n listeners.
 */
public final class SagaMessages {

    private SagaMessages() {
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = ReserveCash.class, name = "ReserveCash"),
            @JsonSubTypes.Type(value = ReleaseCash.class, name = "ReleaseCash"),
            @JsonSubTypes.Type(value = ExecuteOrder.class, name = "ExecuteOrder"),
            @JsonSubTypes.Type(value = SettleTrade.class, name = "SettleTrade")
    })
    public sealed interface SagaCommand {
        UUID orderId();
    }

    /** Hold buying power so the same cash cannot fund two orders. Idempotent on orderId. */
    public record ReserveCash(UUID orderId, UUID accountId, Money amount) implements SagaCommand {
    }

    /** Compensation for ReserveCash. Idempotent: releasing twice must not credit twice. */
    public record ReleaseCash(UUID orderId, UUID accountId, String reason) implements SagaCommand {
    }

    public record ExecuteOrder(UUID orderId, UUID accountId, String isin, Side side,
                               BigDecimal quantity, Money limitPrice) implements SagaCommand {
    }

    /** Book the trade: debit reserved cash by the actual cost, credit the position. */
    public record SettleTrade(UUID orderId, UUID accountId, BigDecimal filledQuantity,
                              Money averagePrice, Money fees) implements SagaCommand {
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = CashReserved.class, name = "CashReserved"),
            @JsonSubTypes.Type(value = CashReservationFailed.class, name = "CashReservationFailed"),
            @JsonSubTypes.Type(value = CashReleased.class, name = "CashReleased"),
            @JsonSubTypes.Type(value = OrderExecuted.class, name = "OrderExecuted"),
            @JsonSubTypes.Type(value = ExecutionFailed.class, name = "ExecutionFailed"),
            @JsonSubTypes.Type(value = TradeSettled.class, name = "TradeSettled"),
            @JsonSubTypes.Type(value = SettlementFailed.class, name = "SettlementFailed")
    })
    public sealed interface SagaReply {
        UUID orderId();
    }

    public record CashReserved(UUID orderId) implements SagaReply {
    }

    public record CashReservationFailed(UUID orderId, String reasonCode) implements SagaReply {
    }

    public record CashReleased(UUID orderId) implements SagaReply {
    }

    /** Terminal execution outcome (all fills aggregated). filledQuantity may be < ordered (expired). */
    public record OrderExecuted(UUID orderId, BigDecimal filledQuantity, Money averagePrice,
                                Money fees) implements SagaReply {
    }

    /** Venue rejected or the order expired with NOTHING filled. */
    public record ExecutionFailed(UUID orderId, String reasonCode) implements SagaReply {
    }

    public record TradeSettled(UUID orderId) implements SagaReply {
    }

    public record SettlementFailed(UUID orderId, String reasonCode) implements SagaReply {
    }
}
