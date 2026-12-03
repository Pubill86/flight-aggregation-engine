package com.ota.flights.domain.validation;

import com.ota.flights.domain.model.Itinerary;
import com.ota.flights.domain.pricing.ExchangeRates;
import com.ota.flights.domain.pricing.FixedExchangeRates;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static com.ota.flights.domain.TestData.CLOCK;
import static com.ota.flights.domain.TestData.EUR;
import static com.ota.flights.domain.TestData.GBP;
import static com.ota.flights.domain.TestData.T0;
import static com.ota.flights.domain.TestData.USD;
import static com.ota.flights.domain.TestData.direct;
import static com.ota.flights.domain.TestData.eur;
import static com.ota.flights.domain.TestData.leg;
import static com.ota.flights.domain.TestData.money;
import static com.ota.flights.domain.TestData.offer;
import static com.ota.flights.domain.validation.ViolationCode.DEPARTED;
import static com.ota.flights.domain.validation.ViolationCode.INVALID_PRICE;
import static com.ota.flights.domain.validation.ViolationCode.SAME_ORIGIN_DESTINATION;
import static com.ota.flights.domain.validation.ViolationCode.UNSUPPORTED_CURRENCY;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("OfferValidator: itinerary rules + price, currency and departure checks")
class OfferValidatorTest {

    private final ExchangeRates rates = new FixedExchangeRates(EUR, Map.of(USD, new BigDecimal("0.92")));
    private final OfferValidator validator =
            new OfferValidator(new ItineraryValidator(ValidationPolicy.defaults()), rates, EUR, CLOCK);

    @Test
    @DisplayName("a priced future offer in the selling currency is valid")
    void valid() {
        assertThat(validator.validate(offer("mock-alpha", "A1", direct(), eur("99.99"))).isValid()).isTrue();
    }

    @Test
    @DisplayName("an offer in another currency with a known rate is valid")
    void convertibleCurrency() {
        assertThat(validator.validate(offer("mock-alpha", "A1", direct(), money("99.99", USD))).isValid()).isTrue();
    }

    @Test
    @DisplayName("an offer in a currency with no rate is rejected")
    void unsupportedCurrency() {
        assertThat(validator.validate(offer("mock-alpha", "A1", direct(), money("99.99", GBP))).codes())
                .containsExactly(UNSUPPORTED_CURRENCY);
    }

    @Test
    @DisplayName("a zero price is rejected")
    void zeroPrice() {
        assertThat(validator.validate(offer("mock-alpha", "A1", direct(), eur("0.00"))).codes())
                .containsExactly(INVALID_PRICE);
    }

    @Test
    @DisplayName("an offer whose first leg has already departed is rejected")
    void departed() {
        Clock afterDeparture = Clock.fixed(T0.toInstant(), ZoneOffset.UTC);
        OfferValidator late = new OfferValidator(new ItineraryValidator(ValidationPolicy.defaults()), rates, EUR, afterDeparture);
        assertThat(late.validate(offer("mock-alpha", "A1", direct(), eur("10"))).codes()).containsExactly(DEPARTED);
    }

    @Test
    @DisplayName("an offer departing one second from now is still valid (boundary)")
    void departingSoon() {
        Clock justBefore = Clock.fixed(T0.toInstant().minusSeconds(1), ZoneOffset.UTC);
        OfferValidator v = new OfferValidator(new ItineraryValidator(ValidationPolicy.defaults()), rates, EUR, justBefore);
        assertThat(v.validate(offer("mock-alpha", "A1", direct(), eur("10"))).isValid()).isTrue();
    }

    @Test
    @DisplayName("itinerary violations are included alongside offer violations")
    void combinesViolations() {
        Itinerary dead = new Itinerary(List.of(leg("IB", "1", "MAD", "MAD", T0, Duration.ofHours(1))));
        assertThat(validator.validate(offer("mock-alpha", "A1", dead, money("0", GBP))).codes())
                .containsExactlyInAnyOrder(SAME_ORIGIN_DESTINATION, INVALID_PRICE, UNSUPPORTED_CURRENCY);
    }
}
