package com.ota.flights.domain.pricing;

import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.ProviderOffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.Map;

import static com.ota.flights.domain.TestData.EUR;
import static com.ota.flights.domain.TestData.GBP;
import static com.ota.flights.domain.TestData.JPY;
import static com.ota.flights.domain.TestData.USD;
import static com.ota.flights.domain.TestData.direct;
import static com.ota.flights.domain.TestData.eur;
import static com.ota.flights.domain.TestData.money;
import static com.ota.flights.domain.TestData.offer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("PricingService (ADR-0003)")
class PricingServiceTest {

    private final ExchangeRates rates = new FixedExchangeRates(EUR, Map.of(USD, new BigDecimal("0.92")));
    private final PricingService pricing = new PricingService(PricingPolicy.defaults(EUR), rates);

    private FlightOffer price(String amount) {
        return pricing.price(offer("mock-alpha", "A1", direct(), eur(amount)), 1);
    }

    @Test
    @DisplayName("applies the default 5% markup: 100.00 EUR -> 105.00 EUR")
    void defaultMarkup() {
        FlightOffer priced = price("100.00");
        assertThat(priced.basePrice()).isEqualTo(eur("100.00"));
        assertThat(priced.markup()).isEqualTo(eur("5.00"));
        assertThat(priced.finalPrice()).isEqualTo(eur("105.00"));
    }

    @ParameterizedTest(name = "base {0} -> final {1}")
    @CsvSource({
            "0.10, 0.11",      // 0.105 -> HALF_UP
            "0.30, 0.32",      // 0.315 -> HALF_UP
            "19.99, 20.99",    // 20.9895
            "123.45, 129.62",  // 129.6225
            "0.01, 0.01",      // 0.0105
            "999999.99, 1049999.99" // 1049999.9895
    })
    @DisplayName("rounds the final price HALF_UP to cents, once")
    void roundsOnce(String base, String expectedFinal) {
        assertThat(price(base).finalPrice().amount()).isEqualByComparingTo(expectedFinal);
    }

    @Test
    @DisplayName("base + markup == final, to the cent, for every amount")
    void componentsAddUp() {
        for (int cents = 1; cents <= 20_000; cents += 7) {
            FlightOffer priced = price(BigDecimal.valueOf(cents, 2).toPlainString());
            assertThat(priced.basePrice().plus(priced.markup())).isEqualTo(priced.finalPrice());
        }
    }

    @Test
    @DisplayName("converts to the selling currency before applying the markup")
    void convertsCurrency() {
        // 100 USD * 0.92 = 92.00 EUR; * 1.05 = 96.60 EUR
        FlightOffer priced = pricing.price(offer("mock-beta", "B1", direct(), money("100", USD)), 1);
        assertThat(priced.basePrice()).isEqualTo(eur("92.00"));
        assertThat(priced.finalPrice()).isEqualTo(eur("96.60"));
    }

    @Test
    @DisplayName("does not round the converted base before marking up (no double rounding)")
    void noDoubleRounding() {
        // 10.005 EUR after conversion: rounding first would give 10.01*1.05=10.5105->10.51,
        // full precision gives 10.005*1.05=10.50525->10.51 as well; pick a case where they differ:
        // 0.475 USD * 1 -> use a rate that produces x.xx5
        PricingService p = new PricingService(PricingPolicy.defaults(EUR),
                new FixedExchangeRates(EUR, Map.of(USD, new BigDecimal("0.5"))));
        // 0.09 USD * 0.5 = 0.045 EUR. Round-first: 0.05*1.05=0.0525->0.05. Full precision: 0.04725->0.05.
        // 0.29 USD * 0.5 = 0.145.     Round-first: 0.15*1.05=0.1575->0.16. Full precision: 0.15225->0.15.
        assertThat(p.price(offer("mock-beta", "B1", direct(), money("0.29", USD)), 1).finalPrice())
                .isEqualTo(eur("0.15"));
    }

    @Test
    @DisplayName("respects currencies without minor units (JPY)")
    void jpy() {
        PricingService yen = new PricingService(PricingPolicy.defaults(JPY), new FixedExchangeRates(JPY, Map.of()));
        FlightOffer priced = yen.price(offer("mock-gamma", "G1", direct(), money("12345", JPY)), 1);
        assertThat(priced.finalPrice().amount()).isEqualByComparingTo("12962"); // 12962.25
        assertThat(priced.finalPrice().amount().scale()).isZero();
    }

    @Test
    @DisplayName("refuses to price an offer in an unsupported currency")
    void unsupportedCurrency() {
        assertThatThrownBy(() -> pricing.price(offer("mock-beta", "B1", direct(), money("1", GBP)), 1))
                .isInstanceOf(UnsupportedCurrencyException.class);
    }

    @Test
    @DisplayName("pricing is idempotent: pricing the same provider offer twice gives the same result")
    void idempotent() {
        ProviderOffer winner = offer("mock-alpha", "A1", direct(), eur("200"));
        assertThat(pricing.price(winner, 2)).isEqualTo(pricing.price(winner, 2));
    }

    @Test
    @DisplayName("markup is applied exactly once: final price is always base x 1.05, never compounded")
    void markupOnce() {
        FlightOffer once = price("100.00");
        // Even if someone fed the final price back in, the domain only prices ProviderOffers;
        // pricing the original base again does not compound.
        FlightOffer again = pricing.price(once.selectedOffer(), 1);
        assertThat(again.finalPrice()).isEqualTo(eur("105.00"));
    }

    @Test
    @DisplayName("keeps the selected offer and the number of competing offers")
    void keepsProvenance() {
        ProviderOffer winner = offer("mock-alpha", "A1", direct(), eur("200"));
        FlightOffer priced = pricing.price(winner, 3);
        assertThat(priced.selectedOffer()).isEqualTo(winner);
        assertThat(priced.offerCount()).isEqualTo(3);
        assertThat(priced.fingerprint()).isEqualTo(winner.fingerprint());
        assertThat(priced.id()).isEqualTo(winner.groupKey().offerId());
    }

    @Nested
    @DisplayName("PricingPolicy")
    class Policy {

        @Test
        @DisplayName("defaults to a 5% markup")
        void defaultRate() {
            assertThat(PricingPolicy.defaults(EUR).markupRate()).isEqualByComparingTo("0.05");
        }

        @Test
        @DisplayName("a configurable markup is honoured (0% and 12.5%)")
        void configurable() {
            PricingService zero = new PricingService(new PricingPolicy(EUR, BigDecimal.ZERO), rates);
            PricingService high = new PricingService(new PricingPolicy(EUR, new BigDecimal("0.125")), rates);
            ProviderOffer o = offer("mock-alpha", "A1", direct(), eur("100"));
            assertThat(zero.price(o, 1).finalPrice()).isEqualTo(eur("100.00"));
            assertThat(high.price(o, 1).finalPrice()).isEqualTo(eur("112.50"));
        }

        @ParameterizedTest
        @ValueSource(strings = {"-0.01", "1", "1.5"})
        @DisplayName("rejects markup outside [0, 1)")
        void rejectsInvalidRate(String rate) {
            assertThatThrownBy(() -> new PricingPolicy(EUR, new BigDecimal(rate)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    @DisplayName("rejects a non-positive offer count")
    void rejectsOfferCount() {
        assertThatThrownBy(() -> pricing.price(offer("mock-alpha", "A1", direct(), eur("1")), 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
