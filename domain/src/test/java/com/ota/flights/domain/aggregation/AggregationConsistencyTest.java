package com.ota.flights.domain.aggregation;

import com.ota.flights.domain.model.ProviderOffer;
import com.ota.flights.domain.pricing.ExchangeRates;
import com.ota.flights.domain.pricing.PricingPolicy;
import com.ota.flights.domain.validation.ValidationPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static com.ota.flights.domain.TestData.CLOCK;
import static com.ota.flights.domain.TestData.EUR;
import static com.ota.flights.domain.TestData.USD;
import static com.ota.flights.domain.TestData.direct;
import static com.ota.flights.domain.TestData.eur;
import static com.ota.flights.domain.TestData.money;
import static com.ota.flights.domain.TestData.offer;
import static com.ota.flights.domain.TestData.oneStop;
import static org.assertj.core.api.Assertions.assertThat;

/** Conditions from the Phase 1 quorum gate (code-reviewer M3, M4). */
@DisplayName("FlightAggregationService consistency under changing rates and redeliveries")
class AggregationConsistencyTest {

    private static final ExchangeRates SAME_CURRENCY_ONLY =
            (from, to) -> from.equals(to) ? Optional.of(BigDecimal.ONE) : Optional.empty();

    private static FlightAggregationService service(ExchangeRates rates) {
        return FlightAggregationService.create(ValidationPolicy.defaults(), PricingPolicy.defaults(EUR), rates, CLOCK);
    }

    /** Answers the first cross-currency lookup with {@code first}, every later one with {@code later}. */
    private static ExchangeRates changingAfterFirstLookup(Optional<BigDecimal> first, Optional<BigDecimal> later) {
        AtomicInteger calls = new AtomicInteger();
        return (from, to) -> from.equals(to)
                ? Optional.of(BigDecimal.ONE)
                : (calls.incrementAndGet() == 1 ? first : later);
    }

    @Test
    @DisplayName("a rate that disappears mid-run does not fail the batch (one snapshot per run)")
    void rateRemovedMidRun() {
        ExchangeRates dropsUsd = changingAfterFirstLookup(Optional.of(new BigDecimal("0.90")), Optional.empty());

        AggregationResult result = service(dropsUsd).aggregate(List.of(offer("mock-beta", "B1", direct(), money("100", USD))));

        assertThat(result.rejected()).isEmpty();
        assertThat(result.offers()).singleElement()
                .satisfies(o -> assertThat(o.finalPrice()).isEqualTo(eur("94.50"))); // 100 * 0.90 * 1.05
    }

    @Test
    @DisplayName("a rate that changes mid-run is applied consistently to selection and pricing")
    void rateChangedMidRun() {
        ExchangeRates drifting = changingAfterFirstLookup(Optional.of(new BigDecimal("0.90")), Optional.of(new BigDecimal("2.00")));

        AggregationResult result = service(drifting).aggregate(List.of(
                offer("mock-alpha", "A1", direct(), eur("95.00")),
                offer("mock-beta", "B1", direct(), money("100", USD))));

        // the first-seen rate (0.90) is used throughout: 90.00 EUR wins and is priced at 94.50
        assertThat(result.offers()).singleElement().satisfies(o -> {
            assertThat(o.selectedOffer().providerOfferId()).isEqualTo("B1");
            assertThat(o.finalPrice()).isEqualTo(eur("94.50"));
        });
    }

    @Test
    @DisplayName("a re-quote of the same provider offer id in one batch: the last occurrence wins, even if pricier")
    void lastRequoteWins() {
        ProviderOffer stale = offer("mock-alpha", "A1", direct(), eur("80"));
        ProviderOffer fresh = offer("mock-alpha", "A1", direct(), eur("120"));

        AggregationResult result = service(SAME_CURRENCY_ONLY).aggregate(List.of(stale, fresh));

        assertThat(result.offers()).singleElement().satisfies(o -> {
            assertThat(o.selectedOffer()).isEqualTo(fresh);
            assertThat(o.offerCount()).isEqualTo(1);
        });
        assertThat(result.stats().duplicatesCollapsed()).isEqualTo(1);
        assertThat(result.stats().received()).isEqualTo(2);
    }

    @Test
    @DisplayName("the same offer id re-sent for another itinerary is published under one group only")
    void sameIdDifferentGroup() {
        ProviderOffer first = offer("mock-alpha", "A1", direct(), eur("80"));
        ProviderOffer second = offer("mock-alpha", "A1", oneStop(), eur("300"));

        AggregationResult result = service(SAME_CURRENCY_ONLY).aggregate(List.of(first, second));

        assertThat(result.offers()).singleElement()
                .satisfies(o -> assertThat(o.selectedOffer()).isEqualTo(second));
    }

    @Test
    @DisplayName("a superseded invalid quote does not count as a rejection")
    void supersededInvalidQuote() {
        ProviderOffer broken = offer("mock-alpha", "A1", direct(), eur("0"));
        ProviderOffer fixed = offer("mock-alpha", "A1", direct(), eur("100"));

        AggregationResult result = service(SAME_CURRENCY_ONLY).aggregate(List.of(broken, fixed));

        assertThat(result.rejected()).isEmpty();
        assertThat(result.offers()).hasSize(1);
    }
}
