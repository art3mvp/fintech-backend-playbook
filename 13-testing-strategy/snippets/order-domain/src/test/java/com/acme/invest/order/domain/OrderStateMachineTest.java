package com.acme.invest.order.domain;

import com.acme.invest.order.testdata.Orders;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static com.acme.invest.order.testdata.OrderBuilder.anOrder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.EnumSource.Mode.EXCLUDE;
import static org.junit.jupiter.params.provider.EnumSource.Mode.INCLUDE;

@DisplayName("Order lifecycle")
class OrderStateMachineTest {

    private static final Instant NOW = Instant.parse("2026-03-02T09:30:00Z");
    private static final Clock FIXED = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void a_placed_order_starts_as_NEW_stamped_with_the_injected_clock() {
        var order = Order.place("ord-1", "acc-1", "US0378331005", Side.BUY, OrderType.LIMIT,
                new BigDecimal("10"), Money.of("150.00", "USD"), FIXED);

        assertThat(order.status()).isEqualTo(OrderStatus.NEW);
        assertThat(order.createdAt()).isEqualTo(NOW); // exact: no "within 1 second of now" fuzziness
        assertThat(order.filledQuantity()).isZero();
    }

    @Test
    void happy_path_new_validated_routed_partially_filled_filled() {
        var filled = Orders.newLimitBuy()       // quantity 10
                .validate()
                .route()
                .applyFill(new BigDecimal("4"))
                .applyFill(new BigDecimal("6"));

        assertThat(filled.status()).isEqualTo(OrderStatus.FILLED);
        assertThat(filled.remainingQuantity()).isZero();
    }

    @Nested
    @DisplayName("fills")
    class Fills {

        @Test
        void a_fill_smaller_than_the_remainder_makes_the_order_partially_filled() {
            var order = Orders.routedLimitBuy().applyFill(new BigDecimal("3"));

            assertThat(order)
                    .extracting(Order::status, Order::filledQuantity)
                    .containsExactly(OrderStatus.PARTIALLY_FILLED, new BigDecimal("3"));
        }

        @Test
        void a_fill_that_completes_the_quantity_makes_the_order_filled() {
            var order = Orders.partiallyFilled("7").applyFill(new BigDecimal("3"));

            assertThat(order.status()).isEqualTo(OrderStatus.FILLED);
        }

        @Test
        void an_overfill_is_rejected_and_the_original_order_is_untouched() {
            var order = Orders.partiallyFilled("7");

            assertThatThrownBy(() -> order.applyFill(new BigDecimal("4")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageStartingWith("Overfill");
            assertThat(order.filledQuantity()).isEqualByComparingTo("7"); // immutability: nothing leaked
        }

        @Test
        void fractional_shares_are_supported() {
            var order = anOrder().withQuantity("0.5").inStatus(OrderStatus.ROUTED).build()
                    .applyFill(new BigDecimal("0.25"));

            assertThat(order.remainingQuantity()).isEqualByComparingTo("0.25");
        }
    }

    @Nested
    @DisplayName("terminal states")
    class TerminalStates {

        @ParameterizedTest(name = "{0} is terminal")
        @EnumSource(value = OrderStatus.class, names = {"FILLED", "CANCELLED", "REJECTED"}, mode = INCLUDE)
        void terminal_states_refuse_cancel(OrderStatus terminal) {
            var order = Orders.inStatus(terminal);

            assertThatThrownBy(order::cancel)
                    .isInstanceOfSatisfying(IllegalOrderTransitionException.class, ex -> {
                        assertThat(ex.from()).isEqualTo(terminal);
                        assertThat(ex.to()).isEqualTo(OrderStatus.CANCELLED);
                    });
        }

        @ParameterizedTest(name = "{0} can still be cancelled")
        @EnumSource(value = OrderStatus.class, names = {"FILLED", "CANCELLED", "REJECTED"}, mode = EXCLUDE)
        void every_live_state_can_be_cancelled(OrderStatus live) {
            assertThat(Orders.inStatus(live).cancel().status()).isEqualTo(OrderStatus.CANCELLED);
        }
    }

    /**
     * Dynamic tests: one generated test per (from, action) pair, so the full 7 x 6 matrix is covered
     * and each cell shows up by name in the report. A @ParameterizedTest with a @MethodSource would
     * also work; @TestFactory is handy when the cases are computed from a table like this one.
     */
    @TestFactory
    Stream<DynamicTest> transition_matrix_matches_the_declared_table() {
        Map<String, UnaryOperator<Order>> actions = Map.of(
                "validate", Order::validate,
                "route", Order::route,
                "cancel", Order::cancel,
                "reject", Order::reject,
                "partial fill", o -> o.applyFill(BigDecimal.ONE),
                "complete fill", o -> o.applyFill(o.remainingQuantity().max(BigDecimal.ONE)));
        Map<String, OrderStatus> targetOf = Map.of(
                "validate", OrderStatus.VALIDATED,
                "route", OrderStatus.ROUTED,
                "cancel", OrderStatus.CANCELLED,
                "reject", OrderStatus.REJECTED,
                "partial fill", OrderStatus.PARTIALLY_FILLED,
                "complete fill", OrderStatus.FILLED);

        return Arrays.stream(OrderStatus.values()).flatMap(from ->
                actions.keySet().stream().sorted().map(action -> {
                    var target = targetOf.get(action);
                    var allowed = from.canTransitionTo(target);
                    var name = "%s --%s--> %s : %s".formatted(from, action, target, allowed ? "allowed" : "refused");
                    return DynamicTest.dynamicTest(name, () -> {
                        var order = Orders.inStatus(from);
                        if (allowed) {
                            assertThat(actions.get(action).apply(order).status()).isEqualTo(target);
                        } else {
                            // Overfill (IllegalArgumentException) can win over the transition check for FILLED orders
                            assertThatThrownBy(() -> actions.get(action).apply(order))
                                    .isInstanceOfAny(IllegalOrderTransitionException.class, IllegalArgumentException.class);
                        }
                    });
                }));
    }
}
