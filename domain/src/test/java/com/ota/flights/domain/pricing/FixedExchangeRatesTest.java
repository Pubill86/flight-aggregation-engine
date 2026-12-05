package com.ota.flights.domain.pricing;

import com.ota.flights.domain.model.Money;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static com.ota.flights.domain.TestData.EUR;
import static com.ota.flights.domain.TestData.GBP;
import static com.ota.flights.domain.TestData.USD;
import static com.ota.flights.domain.TestData.money;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("FixedExchangeRates and CurrencyConverter")
class FixedExchangeRatesTest {

    private final FixedExchangeRates rates = new FixedExchangeRates(EUR, Map.of(USD, new BigDecimal("0.92")));

    @Test
    @DisplayName("same currency always has rate 1")
    void identity() {
        assertThat(rates.rate(EUR, EUR)).hasValueSatisfying(r -> assertThat(r).isEqualByComparingTo("1"));
        assertThat(rates.rate(GBP, GBP)).hasValueSatisfying(r -> assertThat(r).isEqualByComparingTo("1"));
    }

    @Test
    @DisplayName("knows configured rates into the target currency only")
    void knownRates() {
        assertThat(rates.rate(USD, EUR)).hasValueSatisfying(r -> assertThat(r).isEqualByComparingTo("0.92"));
        assertThat(rates.rate(GBP, EUR)).isEmpty();
        assertThat(rates.rate(EUR, USD)).isEmpty();
    }

    @Test
    @DisplayName("rejects non-positive rates")
    void rejectsInvalidRates() {
        assertThatThrownBy(() -> new FixedExchangeRates(EUR, Map.of(USD, BigDecimal.ZERO)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("converter keeps full precision (rounding happens once, in pricing)")
    void converterFullPrecision() {
        CurrencyConverter converter = new CurrencyConverter(rates);
        Money converted = converter.convert(money("0.15", USD), EUR);
        assertThat(converted.amount()).isEqualByComparingTo("0.138");
        assertThat(converted.currency()).isEqualTo(EUR);
    }

    @Test
    @DisplayName("converter rejects a non-positive rate from any ExchangeRates implementation")
    void converterRejectsNonPositiveRate() {
        CurrencyConverter converter = new CurrencyConverter((from, to) -> java.util.Optional.of(BigDecimal.ZERO));
        assertThatThrownBy(() -> converter.convert(money("1", USD), EUR)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("converter fails loudly for an unsupported currency")
    void converterUnsupported() {
        assertThatThrownBy(() -> new CurrencyConverter(rates).convert(money("1", GBP), EUR))
                .isInstanceOf(UnsupportedCurrencyException.class);
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("version: 0 by default, as configured otherwise, never negative; a snapshot keeps its source version")
    void version() {
        assertThat(rates.version()).isZero();
        var v7 = new FixedExchangeRates(EUR, Map.of(USD, new BigDecimal("0.92")), 7);
        assertThat(v7.version()).isEqualTo(7);
        assertThat(com.ota.flights.domain.pricing.RatesSnapshot.of(v7).version()).isEqualTo(7);
        assertThatThrownBy(() -> new FixedExchangeRates(EUR, Map.of(), -1)).isInstanceOf(IllegalArgumentException.class);
    }
}
