package com.acme.invest.order.domain;

import net.jqwik.api.ForAll;
import net.jqwik.api.Label;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.Size;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * Model-free state-machine property: throw random sequences of commands at an order and check
 * invariants after every step. Commands that are illegal in the current state must be refused,
 * and the refusal itself is checked against the transition table (an assertion such as
 * "order is unchanged" would be vacuous here: the record is immutable, so it can never fail).
 *
 * <p>jqwik also has a dedicated stateful-testing API (action chains); a plain list of commands is
 * enough here because Order is immutable and cheap to create.
 */
class OrderLifecycleProperties {

    enum Command {
        VALIDATE(Order::validate),
        ROUTE(Order::route),
        FILL_ONE(o -> o.applyFill(BigDecimal.ONE)),
        FILL_REST(o -> o.applyFill(o.remainingQuantity().max(BigDecimal.ONE))),
        CANCEL(Order::cancel),
        REJECT(Order::reject);

        final UnaryOperator<Order> apply;

        Command(UnaryOperator<Order> apply) { this.apply = apply; }
    }

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-02T09:30:00Z"), ZoneOffset.UTC);

    @Property(tries = 2_000)
    @Label("an order never leaves a terminal state and never overfills")
    void invariants_hold_for_any_command_sequence(@ForAll @Size(max = 40) List<Command> commands) {
        var order = Order.place("ord-1", "acc-1", "US0378331005", Side.BUY, OrderType.MARKET,
                new BigDecimal("5"), null, CLOCK);

        for (var command : commands) { // a loop, not a stream: each step depends on the previous state
            var before = order;
            try {
                order = command.apply.apply(order);
            } catch (IllegalOrderTransitionException refused) {
                // the refusal must be justified by the transition table, not an accident
                assertThat(refused.from()).isEqualTo(before.status());
                assertThat(before.status().canTransitionTo(refused.to())).isFalse();
                continue;
            } catch (IllegalArgumentException overfill) {
                // with quantity 5 and fills of >= 1 unit, only a fully filled order can be overfilled
                assertThat(before.status()).isEqualTo(OrderStatus.FILLED);
                continue;
            }
            if (before.status().isTerminal()) {
                fail("%s accepted %s while in terminal state %s", before.orderId(), command, before.status());
            }
            assertThat(before.status().canTransitionTo(order.status())).isTrue();
            assertThat(order.filledQuantity()).isBetween(before.filledQuantity(), order.quantity()); // monotonic, bounded
            assertThat(order.status() == OrderStatus.FILLED)
                    .isEqualTo(order.filledQuantity().compareTo(order.quantity()) == 0);
        }
    }
}
