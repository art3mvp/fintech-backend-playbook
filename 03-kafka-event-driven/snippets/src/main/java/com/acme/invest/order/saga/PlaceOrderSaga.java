package com.acme.invest.order.saga;

import com.acme.invest.common.events.EventEnvelope;
import com.acme.invest.common.money.Money;
import com.acme.invest.order.OrderEntity;
import com.acme.invest.order.OrderEntity.Status;
import com.acme.invest.order.OrderRepository;
import com.acme.invest.order.events.OrderEvent;
import com.acme.invest.order.outbox.OutboxWriter;
import com.acme.invest.order.saga.PlaceOrderSagaState.Step;
import com.acme.invest.order.saga.SagaMessages.CashReleased;
import com.acme.invest.order.saga.SagaMessages.CashReservationFailed;
import com.acme.invest.order.saga.SagaMessages.CashReserved;
import com.acme.invest.order.saga.SagaMessages.ExecuteOrder;
import com.acme.invest.order.saga.SagaMessages.ExecutionFailed;
import com.acme.invest.order.saga.SagaMessages.OrderExecuted;
import com.acme.invest.order.saga.SagaMessages.ReleaseCash;
import com.acme.invest.order.saga.SagaMessages.ReserveCash;
import com.acme.invest.order.saga.SagaMessages.SagaCommand;
import com.acme.invest.order.saga.SagaMessages.SagaReply;
import com.acme.invest.order.saga.SagaMessages.SettleTrade;
import com.acme.invest.order.saga.SagaMessages.SettlementFailed;
import com.acme.invest.order.saga.SagaMessages.TradeSettled;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Orchestrated saga: order -> reserve cash -> execute -> settle.
 *
 * <pre>
 * RESERVING_CASH --CashReserved--------------> EXECUTING --OrderExecuted--> SETTLING --TradeSettled--> COMPLETED
 *       |                                          |                           |
 *       +--CashReservationFailed--> REJECTED       +--ExecutionFailed-->       +--SettlementFailed--> NEEDS_ATTENTION
 *                                                     COMPENSATING                (pivot passed: the trade happened at the
 *                                                     --CashReleased--> COMPENSATED  venue, it cannot be "undone"; retry/ops)
 * </pre>
 *
 * Every step: load state, validate the transition, mutate state + order, write the next command to
 * the OUTBOX, all in ONE local transaction. No Kafka send happens inside business code.
 * Duplicate or late replies are harmless: they do not match the current step and are ignored.
 */
@Service
public class PlaceOrderSaga {

    private static final Logger log = LoggerFactory.getLogger(PlaceOrderSaga.class);
    private static final String SOURCE = "order-service";
    private static final String PORTFOLIO_COMMANDS = "portfolio.commands.v1";
    private static final String EXECUTION_COMMANDS = "execution.commands.v1";

    private final PlaceOrderSagaRepository sagas;
    private final OrderRepository orders;
    private final OutboxWriter outbox;
    private final Clock clock;

    public PlaceOrderSaga(PlaceOrderSagaRepository sagas, OrderRepository orders, OutboxWriter outbox, Clock clock) {
        this.sagas = sagas;
        this.orders = orders;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** Called inside the placeOrder transaction, right after OrderPlaced was written to the outbox. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void start(OrderEntity order, EventEnvelope<OrderEvent.OrderPlaced> placed) {
        var saga = new PlaceOrderSagaState(order.getOrderId(), order.getAccountId(),
                placed.correlationId(), clock.instant().plus(Duration.ofSeconds(30)));
        sagas.save(saga);
        send(saga, placed, new ReserveCash(order.getOrderId(), order.getAccountId(),
                placed.payload().estimatedCost()));
    }

    @Transactional
    public void handle(EventEnvelope<SagaReply> reply) {
        var saga = sagas.findById(reply.payload().orderId()).orElse(null);
        if (saga == null) {
            // Reply for a saga we never started (or already archived). Not retryable: log loudly.
            log.error("No saga for orderId={} eventId={}", reply.payload().orderId(), reply.eventId());
            return;
        }
        var order = orders.findById(saga.getOrderId()).orElseThrow();
        Instant now = clock.instant();

        // Pattern matching on (current step, reply). Anything not listed is a duplicate/late reply.
        switch (reply.payload()) {
            case CashReserved r when saga.getStep() == Step.RESERVING_CASH -> {
                order.transitionTo(Status.ROUTED);
                saga.moveTo(Step.EXECUTING, null);      // DAY order: deadline set by market calendar
                send(saga, reply, new ExecuteOrder(order.getOrderId(), order.getAccountId(), order.getIsin(),
                        order.getSide(), order.getQuantity(), limitPrice(order)));
            }
            case CashReservationFailed r when saga.getStep() == Step.RESERVING_CASH -> {
                order.transitionTo(Status.REJECTED);
                saga.fail(Step.REJECTED, r.reasonCode()); // nothing to compensate
            }
            case OrderExecuted r when saga.getStep() == Step.EXECUTING -> {
                order.transitionTo(r.filledQuantity().compareTo(order.getQuantity()) < 0
                        ? Status.PARTIALLY_FILLED : Status.FILLED);
                saga.moveTo(Step.SETTLING, now.plus(Duration.ofMinutes(5)));
                // SettleTrade consumes the reservation for the filled part and releases the rest.
                send(saga, reply, new SettleTrade(order.getOrderId(), order.getAccountId(),
                        r.filledQuantity(), r.averagePrice(), r.fees()));
            }
            case ExecutionFailed r when saga.getStep() == Step.EXECUTING -> {
                saga.moveTo(Step.COMPENSATING, now.plus(Duration.ofSeconds(30)));
                send(saga, reply, new ReleaseCash(order.getOrderId(), order.getAccountId(), r.reasonCode()));
            }
            case CashReleased r when saga.getStep() == Step.COMPENSATING -> {
                order.transitionTo(Status.REJECTED);
                saga.fail(Step.COMPENSATED, "execution failed, cash released");
            }
            case TradeSettled r when saga.getStep() == Step.SETTLING -> saga.moveTo(Step.COMPLETED, null);
            case SettlementFailed r when saga.getStep() == Step.SETTLING ->
                // Past the pivot: shares were bought at the venue. Compensation would mean selling them
                // (market risk for the client). Forward recovery instead: alert ops, retry settlement.
                    saga.fail(Step.NEEDS_ATTENTION, r.reasonCode());
            default -> log.info("Ignoring {} for order {} in step {} (duplicate or late)",
                    reply.eventType(), saga.getOrderId(), saga.getStep());
        }
        // JPA dirty checking flushes order + saga on commit; @Version on both guards concurrent edits.
    }

    private void send(PlaceOrderSagaState saga, EventEnvelope<?> cause, SagaCommand command) {
        var envelope = cause.caused(command.getClass().getSimpleName(), 1, clock.instant(), SOURCE, command);
        // Cash commands keyed by account (serialise all cash mutations of an account),
        // execution commands keyed by order.
        String topic = command instanceof ExecuteOrder ? EXECUTION_COMMANDS : PORTFOLIO_COMMANDS;
        String key = command instanceof ExecuteOrder ? saga.getOrderId().toString() : saga.getAccountId().toString();
        outbox.append(topic, key, "PlaceOrderSaga", saga.getOrderId().toString(), 0L, envelope);
    }

    private static Money limitPrice(OrderEntity order) {
        return order.getLimitPrice() == null ? null : Money.of(order.getLimitPrice().toPlainString(), order.getCurrency());
    }
}
