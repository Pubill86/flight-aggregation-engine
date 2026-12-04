package com.ota.flights.domain.aggregation;

import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.Itinerary;
import com.ota.flights.domain.model.ProviderOffer;
import com.ota.flights.domain.pricing.ExchangeRates;
import com.ota.flights.domain.pricing.FixedExchangeRates;
import com.ota.flights.domain.pricing.PricingPolicy;
import com.ota.flights.domain.validation.ValidationPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.ota.flights.domain.TestData.CLOCK;
import static com.ota.flights.domain.TestData.EUR;
import static com.ota.flights.domain.TestData.GBP;
import static com.ota.flights.domain.TestData.T0;
import static com.ota.flights.domain.TestData.USD;
import static com.ota.flights.domain.TestData.business;
import static com.ota.flights.domain.TestData.direct;
import static com.ota.flights.domain.TestData.eur;
import static com.ota.flights.domain.TestData.leg;
import static com.ota.flights.domain.TestData.money;
import static com.ota.flights.domain.TestData.offer;
import static com.ota.flights.domain.TestData.oneStop;
import static com.ota.flights.domain.validation.ViolationCode.BROKEN_CONNECTION;
import static com.ota.flights.domain.validation.ViolationCode.NON_POSITIVE_DURATION;
import static com.ota.flights.domain.validation.ViolationCode.UNSUPPORTED_CURRENCY;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Domain-level integration test: validation, deduplication, cheapest selection and pricing
 * working together exactly as the brief describes.
 */
@DisplayName("FlightAggregationService: validate -> dedup -> select cheapest -> price")
class FlightAggregationServiceTest {

    private final ExchangeRates rates = new FixedExchangeRates(EUR, Map.of(USD, new BigDecimal("0.90")));
    private final FlightAggregationService service = FlightAggregationService.create(
            ValidationPolicy.defaults(), PricingPolicy.defaults(EUR), rates, CLOCK);

    private static Itinerary deadLegItinerary() {
        return new Itinerary(List.of(leg("IB", "9", "MAD", "BCN", T0, Duration.ZERO)));
    }

    private static Itinerary brokenConnection() {
        var first = leg("IB", "3170", "MAD", "LHR", T0, Duration.ofMinutes(150));
        var second = leg("BA", "117", "LGW", "JFK", first.arrival().plusHours(2), Duration.ofHours(8));
        return new Itinerary(List.of(first, second));
    }

    @Test
    @DisplayName("brief scenario: 3 providers, duplicates, a dead leg and a broken connection")
    void fullScenario() {
        List<ProviderOffer> input = List.of(
                offer("mock-alpha", "A1", direct(), eur("120.00")),
                offer("mock-beta", "B1", direct(), eur("100.00")),             // cheapest for direct()
                offer("mock-gamma", "G1", direct(), money("115.00", USD)),     // 103.50 EUR
                offer("mock-alpha", "A2", oneStop(), eur("450.00")),
                offer("mock-gamma", "G2", oneStop(), eur("430.00")),           // cheapest for oneStop()
                offer("mock-beta", "B2", deadLegItinerary(), eur("10.00")),    // dead leg
                offer("mock-gamma", "G3", brokenConnection(), eur("5.00")),    // invalid connection
                offer("mock-beta", "B3", direct(), money("50.00", GBP)));      // unsupported currency

        AggregationResult result = service.aggregate(input);

        assertThat(result.offers()).hasSize(2);
        FlightOffer directOffer = result.offers().stream()
                .filter(o -> o.itinerary().equals(direct())).findFirst().orElseThrow();
        assertThat(directOffer.selectedOffer().providerOfferId()).isEqualTo("B1");
        assertThat(directOffer.finalPrice()).isEqualTo(eur("105.00"));
        assertThat(directOffer.offerCount()).isEqualTo(3);

        FlightOffer oneStopOffer = result.offers().stream()
                .filter(o -> o.itinerary().equals(oneStop())).findFirst().orElseThrow();
        assertThat(oneStopOffer.selectedOffer().providerOfferId()).isEqualTo("G2");
        assertThat(oneStopOffer.finalPrice()).isEqualTo(eur("451.50"));

        AggregationStats stats = result.stats();
        assertThat(stats.received()).isEqualTo(8);
        assertThat(stats.rejected()).isEqualTo(3);
        assertThat(stats.duplicatesCollapsed()).isEqualTo(3); // 3->1 and 2->1
        assertThat(stats.published()).isEqualTo(2);
        assertThat(stats.rejectionsByReason())
                .containsEntry(NON_POSITIVE_DURATION, 1L)
                .containsEntry(BROKEN_CONNECTION, 1L)
                .containsEntry(UNSUPPORTED_CURRENCY, 1L);
        assertThat(stats.received()).isEqualTo(stats.rejected() + stats.duplicatesCollapsed() + stats.published());
    }

    @Test
    @DisplayName("an invalid offer never wins, even when it is the cheapest")
    void invalidCheapestDoesNotWin() {
        Itinerary sameButDead = new Itinerary(List.of(leg("IB", "3001", "MAD", "BCN", T0, Duration.ZERO)));
        AggregationResult result = service.aggregate(List.of(
                offer("mock-alpha", "A1", direct(), eur("200")),
                offer("mock-beta", "B1", sameButDead, eur("1"))));
        assertThat(result.offers()).singleElement()
                .satisfies(o -> assertThat(o.selectedOffer().providerOfferId()).isEqualTo("A1"));
    }

    @Test
    @DisplayName("rejected offers are returned with their reasons (for DLQ/metrics)")
    void rejectedOffersAreReported() {
        ProviderOffer bad = offer("mock-beta", "B2", deadLegItinerary(), eur("10"));
        AggregationResult result = service.aggregate(List.of(bad));
        assertThat(result.offers()).isEmpty();
        assertThat(result.rejected()).singleElement().satisfies(r -> {
            assertThat(r.offer()).isEqualTo(bad);
            assertThat(r.result().codes()).containsExactly(NON_POSITIVE_DURATION);
        });
    }

    @Test
    @DisplayName("different fares of the same flight are both published")
    void fareSeparation() {
        AggregationResult result = service.aggregate(List.of(
                offer("mock-alpha", "A1", direct(), eur("100")),
                offer("mock-alpha", "A2", direct(), eur("400"), business())));
        assertThat(result.offers()).hasSize(2);
        assertThat(result.stats().duplicatesCollapsed()).isZero();
    }

    @Test
    @DisplayName("empty input yields an empty result with zeroed stats")
    void emptyInput() {
        AggregationResult result = service.aggregate(List.of());
        assertThat(result.offers()).isEmpty();
        assertThat(result.stats().received()).isZero();
    }

    @Test
    @DisplayName("all-invalid input yields no offers and does not throw")
    void allInvalid() {
        AggregationResult result = service.aggregate(List.of(
                offer("mock-beta", "B2", deadLegItinerary(), eur("10")),
                offer("mock-gamma", "G3", brokenConnection(), eur("5"))));
        assertThat(result.offers()).isEmpty();
        assertThat(result.stats().rejected()).isEqualTo(2);
    }

    @Test
    @DisplayName("replaying the same batch produces identical output (idempotent, deterministic)")
    void replayIsIdempotent() {
        List<ProviderOffer> input = new ArrayList<>(List.of(
                offer("mock-alpha", "A1", direct(), eur("120.00")),
                offer("mock-beta", "B1", direct(), eur("100.00")),
                offer("mock-gamma", "G2", oneStop(), eur("430.00"))));
        AggregationResult first = service.aggregate(input);
        AggregationResult second = service.aggregate(input.reversed());
        assertThat(second.offers()).isEqualTo(first.offers());
    }

    @Test
    @DisplayName("handles a large batch (50k offers -> 25k groups) correctly; timing belongs to the perf suite")
    void largeBatch() {
        List<ProviderOffer> input = new ArrayList<>();
        for (int i = 0; i < 25_000; i++) {
            var it = new Itinerary(List.of(leg("IB", String.valueOf(1 + i % 9999), "MAD", "BCN",
                    T0.plusMinutes(i / 9999), Duration.ofMinutes(75))));
            input.add(offer("mock-alpha", "A" + i, it, eur("100")));
            input.add(offer("mock-beta", "B" + i, it, eur("99")));
        }
        AggregationResult result = service.aggregate(input);

        assertThat(result.offers()).hasSize(25_000);
        assertThat(result.offers()).allSatisfy(o -> {
            assertThat(o.finalPrice()).isEqualTo(eur("103.95"));
            assertThat(o.selectedOffer().provider().value()).isEqualTo("mock-beta");
        });
        assertThat(result.stats().duplicatesCollapsed()).isEqualTo(25_000);
    }

    @Test
    @DisplayName("the result carries the version of the rates snapshot that priced it")
    void ratesVersion() {
        var versioned = FlightAggregationService.create(ValidationPolicy.defaults(), PricingPolicy.defaults(EUR),
                new FixedExchangeRates(EUR, Map.of(USD, new BigDecimal("0.90")), 3), CLOCK);
        assertThat(versioned.aggregate(List.of()).ratesVersion()).isEqualTo(3);
        assertThat(service.aggregate(List.of()).ratesVersion()).isZero();
    }
}
