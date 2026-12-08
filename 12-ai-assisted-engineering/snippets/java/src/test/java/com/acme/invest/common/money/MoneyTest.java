package com.acme.invest.common.money;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MoneyTest {

    @Test
    void addingCentsIsExact() {
        // the double version of this loop ends at 10000.000000171856
        Money total = Money.of("0.00", "EUR");
        for (int i = 0; i < 1_000_000; i++) {
            total = total.plus(Money.of("0.01", "EUR"));
        }
        assertThat(total.amount()).isEqualByComparingTo("10000.00");
    }

    @Test
    void roundingUsesCurrencyMinorUnitsAndHalfEven() {
        assertThat(Money.of("1.005", "EUR").roundedToMinorUnits().amount()).isEqualByComparingTo("1.00");
        assertThat(Money.of("1.015", "EUR").roundedToMinorUnits().amount()).isEqualByComparingTo("1.02");
        assertThat(Money.of("199.5", "JPY").roundedToMinorUnits().amount()).isEqualByComparingTo("200");
    }

    @Test
    void scaleDoesNotBreakValueEquality() {
        assertThat(Money.of("10.0", "EUR").isSameValueAs(Money.of("10.00", "EUR"))).isTrue();
        // record equals() is scale-sensitive on purpose: use isSameValueAs/compareTo for business logic
        assertThat(Money.of("10.0", "EUR")).isNotEqualTo(Money.of("10.00", "EUR"));
    }

    @Test
    void mixingCurrenciesFailsLoudly() {
        assertThatThrownBy(() -> Money.of("1.00", "EUR").plus(Money.of("1.00", "USD")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Currency mismatch");
    }

    @Test
    void timesIsExact() {
        assertThat(Money.of("100.10", "EUR").times(new BigDecimal("15")).amount())
                .isEqualByComparingTo("1501.50");
    }
}
