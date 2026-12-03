package com.ota.flights.domain;

import com.ota.flights.domain.aggregation.AggregationStats;
import com.ota.flights.domain.aggregation.RejectedOffer;
import com.ota.flights.domain.aggregation.SelectedOffer;
import com.ota.flights.domain.model.CabinClass;
import com.ota.flights.domain.model.FareAttributes;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.domain.model.ProviderId;
import com.ota.flights.domain.model.ProviderOffer;
import com.ota.flights.domain.validation.ValidationResult;
import com.ota.flights.domain.validation.Violation;
import com.ota.flights.domain.validation.ViolationCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;
import java.util.UUID;

import static com.ota.flights.domain.TestData.business;
import static com.ota.flights.domain.TestData.direct;
import static com.ota.flights.domain.TestData.eur;
import static com.ota.flights.domain.TestData.offer;
import static com.ota.flights.domain.TestData.oneStop;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Failure cases for the invariants guarding the domain's records. */
@DisplayName("Domain invariants reject inconsistent objects")
class InvariantsTest {

    private final ProviderOffer winner = offer("mock-alpha", "A1", direct(), eur("100"));

    @Test
    @DisplayName("ProviderOffer: blank or oversized provider offer id")
    void providerOfferId() {
        assertThatThrownBy(() -> offer("mock-alpha", "  ", direct(), eur("1"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> offer("mock-alpha", "x".repeat(129), direct(), eur("1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(offer("mock-alpha", " A1 ", direct(), eur("1")).providerOfferId()).isEqualTo("A1");
        assertThatThrownBy(() -> new ProviderOffer(new ProviderId("a"), "1", direct(), null, eur("1")))
                .isInstanceOf(NullPointerException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 10})
    @DisplayName("FareAttributes: checked bags outside 0..9")
    void checkedBags(int bags) {
        assertThatThrownBy(() -> new FareAttributes(CabinClass.ECONOMY, bags, false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("FlightOffer: base + markup must equal final")
    void flightOfferPriceConsistency() {
        FlightOfferId id = winner.groupKey().offerId();
        assertThatThrownBy(() -> new FlightOffer(id, winner, eur("100"), eur("5"), eur("106"), 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("FlightOffer: id must be derived from the selected offer's group")
    void flightOfferId() {
        assertThatThrownBy(() -> new FlightOffer(new FlightOfferId(UUID.randomUUID()), winner,
                eur("100"), eur("5"), eur("105"), 1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("FlightOffer: offer count must be positive")
    void flightOfferCount() {
        FlightOfferId id = winner.groupKey().offerId();
        assertThatThrownBy(() -> new FlightOffer(id, winner, eur("100"), eur("5"), eur("105"), 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("FlightOfferId: deterministic, version-8 UUID, different per fare")
    void flightOfferIdDerivation() {
        UUID id = winner.groupKey().offerId().value();
        assertThat(id.version()).isEqualTo(8);
        assertThat(id.variant()).isEqualTo(2);
        assertThat(offer("mock-beta", "B9", direct(), eur("5")).groupKey().offerId()).isEqualTo(winner.groupKey().offerId());
        assertThat(offer("mock-beta", "B9", direct(), eur("5"), business()).groupKey().offerId())
                .isNotEqualTo(winner.groupKey().offerId());
        assertThat(FlightOfferId.parse(id.toString()).value()).isEqualTo(id);
    }

    @Test
    @DisplayName("SelectedOffer: winner must belong to the group, count >= 1")
    void selectedOffer() {
        ProviderOffer other = offer("mock-alpha", "A2", oneStop(), eur("1"));
        assertThatThrownBy(() -> new SelectedOffer(winner.groupKey(), other, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SelectedOffer(winner.groupKey(), winner, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("RejectedOffer: needs at least one violation")
    void rejectedOffer() {
        assertThatThrownBy(() -> new RejectedOffer(winner, ValidationResult.valid()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("AggregationStats: counters must add up and be non-negative")
    void stats() {
        assertThatThrownBy(() -> new AggregationStats(5, 1, 1, 1, Map.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AggregationStats(-1, -1, 0, 0, Map.of())).isInstanceOf(IllegalArgumentException.class);
        assertThat(new AggregationStats(3, 1, 1, 1, Map.of(ViolationCode.DEPARTED, 1L)).published()).isEqualTo(1);
    }

    @Test
    @DisplayName("Violation: leg index must be -1 (no leg) or a valid index")
    void violation() {
        assertThatThrownBy(() -> new Violation(ViolationCode.DEPARTED, -2, "x")).isInstanceOf(IllegalArgumentException.class);
        assertThat(new Violation(ViolationCode.DEPARTED, Violation.NO_LEG, "x").legIndex()).isEqualTo(-1);
    }

    @Test
    @DisplayName("ValidationResult.and merges violations from both sides")
    void validationResultAnd() {
        ValidationResult a = new ValidationResult(java.util.List.of(new Violation(ViolationCode.DEPARTED, -1, "a")));
        ValidationResult b = new ValidationResult(java.util.List.of(new Violation(ViolationCode.INVALID_PRICE, -1, "b")));
        assertThat(a.and(b).codes()).containsExactly(ViolationCode.DEPARTED, ViolationCode.INVALID_PRICE);
        assertThat(ValidationResult.valid().and(a)).isSameAs(a);
        assertThat(a.and(ValidationResult.valid())).isSameAs(a);
    }
}
