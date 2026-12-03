package com.ota.flights.domain.aggregation;

import com.ota.flights.domain.model.OfferGroupKey;
import com.ota.flights.domain.model.ProviderOffer;
import com.ota.flights.domain.pricing.CurrencyConverter;
import com.ota.flights.domain.pricing.FixedExchangeRates;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static com.ota.flights.domain.TestData.EUR;
import static com.ota.flights.domain.TestData.USD;
import static com.ota.flights.domain.TestData.business;
import static com.ota.flights.domain.TestData.direct;
import static com.ota.flights.domain.TestData.eur;
import static com.ota.flights.domain.TestData.money;
import static com.ota.flights.domain.TestData.offer;
import static com.ota.flights.domain.TestData.oneStop;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("CheapestOfferSelector (deduplication, ADR-0002)")
class CheapestOfferSelectorTest {

    private final CheapestOfferSelector selector = new CheapestOfferSelector(
            new CurrencyConverter(new FixedExchangeRates(EUR, Map.of(USD, new BigDecimal("0.90")))), EUR);

    @Test
    @DisplayName("a single offer is its own winner")
    void single() {
        ProviderOffer only = offer("mock-alpha", "A1", direct(), eur("100"));
        assertThat(selector.select(List.of(only))).singleElement()
                .satisfies(g -> {
                    assertThat(g.winner()).isEqualTo(only);
                    assertThat(g.offerCount()).isEqualTo(1);
                });
    }

    @Test
    @DisplayName("collapses the same itinerary from three providers and keeps the cheapest")
    void cheapestAcrossProviders() {
        ProviderOffer alpha = offer("mock-alpha", "A1", direct(), eur("120.00"));
        ProviderOffer beta = offer("mock-beta", "B1", direct(), eur("99.50"));
        ProviderOffer gamma = offer("mock-gamma", "G1", direct(), eur("101.00"));

        List<SelectedOffer> result = selector.select(List.of(alpha, beta, gamma));

        assertThat(result).singleElement().satisfies(g -> {
            assertThat(g.winner()).isEqualTo(beta);
            assertThat(g.offerCount()).isEqualTo(3);
        });
    }

    @Test
    @DisplayName("compares prices in the selling currency, not nominal amounts")
    void comparesConvertedPrices() {
        ProviderOffer eurOffer = offer("mock-alpha", "A1", direct(), eur("95.00"));
        ProviderOffer usdOffer = offer("mock-beta", "B1", direct(), money("100.00", USD)); // = 90.00 EUR
        assertThat(selector.select(List.of(eurOffer, usdOffer))).singleElement()
                .satisfies(g -> assertThat(g.winner()).isEqualTo(usdOffer));
    }

    @Test
    @DisplayName("ties are broken deterministically by provider id, then offer id")
    void deterministicTieBreak() {
        ProviderOffer gamma = offer("mock-gamma", "G1", direct(), eur("100"));
        ProviderOffer alpha2 = offer("mock-alpha", "A2", direct(), eur("100.00"));
        ProviderOffer alpha1 = offer("mock-alpha", "A1", direct(), eur("100.0"));

        assertThat(selector.select(List.of(gamma, alpha2, alpha1)).getFirst().winner()).isEqualTo(alpha1);
        assertThat(selector.select(List.of(alpha1, gamma, alpha2)).getFirst().winner()).isEqualTo(alpha1);
    }

    @Test
    @DisplayName("does not merge different itineraries")
    void differentItinerariesStaySeparate() {
        List<SelectedOffer> result = selector.select(List.of(
                offer("mock-alpha", "A1", direct(), eur("100")),
                offer("mock-alpha", "A2", oneStop(), eur("50"))));
        assertThat(result).hasSize(2);
    }

    @Test
    @DisplayName("does not merge commercially different fares of the same itinerary")
    void differentFaresStaySeparate() {
        ProviderOffer economy = offer("mock-alpha", "A1", direct(), eur("100"));
        ProviderOffer businessFare = offer("mock-beta", "B1", direct(), eur("400"), business());

        List<SelectedOffer> result = selector.select(List.of(economy, businessFare));

        assertThat(result).hasSize(2)
                .extracting(SelectedOffer::winner)
                .containsExactlyInAnyOrder(economy, businessFare);
        assertThat(economy.groupKey()).isNotEqualTo(businessFare.groupKey());
        assertThat(economy.fingerprint()).isEqualTo(businessFare.fingerprint());
    }

    @Test
    @DisplayName("an exact redelivery of the same provider offer is counted once")
    void sameProviderOfferTwice() {
        ProviderOffer a = offer("mock-alpha", "A1", direct(), eur("100"));
        assertThat(selector.select(List.of(a, a))).singleElement()
                .satisfies(g -> assertThat(g.offerCount()).isEqualTo(1));
    }

    @Test
    @DisplayName("empty input gives empty output")
    void empty() {
        assertThat(selector.select(List.of())).isEmpty();
    }

    @Test
    @DisplayName("output order is deterministic regardless of input order")
    void deterministicOutputOrder() {
        List<ProviderOffer> offers = List.of(
                offer("mock-alpha", "A1", direct(), eur("100")),
                offer("mock-alpha", "A2", oneStop(), eur("50")),
                offer("mock-beta", "B1", direct(), eur("400"), business()));
        List<OfferGroupKey> forward = selector.select(offers).stream().map(SelectedOffer::key).toList();
        List<OfferGroupKey> backward = selector.select(offers.reversed()).stream().map(SelectedOffer::key).toList();
        assertThat(forward).isEqualTo(backward);
    }
}
