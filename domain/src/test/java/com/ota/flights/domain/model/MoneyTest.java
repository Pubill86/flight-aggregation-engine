package com.ota.flights.domain.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static com.ota.flights.domain.TestData.EUR;
import static com.ota.flights.domain.TestData.JPY;
import static com.ota.flights.domain.TestData.USD;
import static com.ota.flights.domain.TestData.eur;
import static com.ota.flights.domain.TestData.money;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Money")
class MoneyTest {

    @Test
    @DisplayName("rejects negative amounts")
    void rejectsNegative() {
        assertThatThrownBy(() -> eur("-0.01")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("rejects null amount or currency")
    void rejectsNulls() {
        assertThatThrownBy(() -> new Money(null, EUR)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Money(BigDecimal.ONE, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("equality ignores BigDecimal scale (100.0 EUR == 100.00 EUR)")
    void equalityIgnoresScale() {
        assertThat(eur("100.0")).isEqualTo(eur("100.00"));
        assertThat(eur("100.0")).hasSameHashCodeAs(eur("100.00"));
    }

    @Test
    @DisplayName("same amount in different currencies is not equal")
    void currencyMatters() {
        assertThat(eur("10")).isNotEqualTo(money("10", USD));
    }

    @Test
    @DisplayName("adds and subtracts within the same currency")
    void arithmetic() {
        assertThat(eur("10.25").plus(eur("0.75"))).isEqualTo(eur("11.00"));
        assertThat(eur("10.25").minus(eur("0.25"))).isEqualTo(eur("10"));
    }

    @Test
    @DisplayName("refuses arithmetic across currencies")
    void refusesMixedCurrencies() {
        assertThatThrownBy(() -> eur("1").plus(money("1", USD))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> eur("1").compareTo(money("1", USD))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("refuses a subtraction that would go negative")
    void refusesNegativeResult() {
        assertThatThrownBy(() -> eur("1").minus(eur("2"))).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest(name = "{0} {1} rounds to {2}")
    @CsvSource({
            "10.005, EUR, 10.01",
            "10.004, EUR, 10.00",
            "10.0049999, EUR, 10.00",
            "1234.5, JPY, 1235",
            "1234.4, JPY, 1234",
            "0.125, USD, 0.13"
    })
    @DisplayName("rounds HALF_UP to the currency's minor units (ADR-0003)")
    void roundsToMinorUnits(String amount, String currency, String expected) {
        Money rounded = money(amount, java.util.Currency.getInstance(currency)).roundedToMinorUnits();
        assertThat(rounded.amount()).isEqualByComparingTo(expected);
        assertThat(rounded.amount().scale())
                .isEqualTo(java.util.Currency.getInstance(currency).getDefaultFractionDigits());
    }

    @Test
    @DisplayName("JPY has no minor units")
    void jpyHasNoDecimals() {
        assertThat(money("100", JPY).roundedToMinorUnits().amount().scale()).isZero();
    }

    @Test
    @DisplayName("isZero is true only for a zero amount")
    void isZero() {
        assertThat(eur("0.00").isZero()).isTrue();
        assertThat(eur("0.01").isZero()).isFalse();
    }
}
