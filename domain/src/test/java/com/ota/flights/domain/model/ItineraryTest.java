package com.ota.flights.domain.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static com.ota.flights.domain.TestData.T0;
import static com.ota.flights.domain.TestData.direct;
import static com.ota.flights.domain.TestData.leg;
import static com.ota.flights.domain.TestData.oneStop;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("FlightLeg and Itinerary")
class ItineraryTest {

    @Nested
    @DisplayName("FlightLeg")
    class FlightLegTest {

        @Test
        @DisplayName("requires every field (missing data cannot form a leg)")
        void requiresAllFields() {
            assertThatThrownBy(() -> new FlightLeg(null, new FlightNumber("1"), new AirportCode("MAD"),
                    new AirportCode("BCN"), T0, T0.plusHours(1))).isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new FlightLeg(new AirlineCode("IB"), null, new AirportCode("MAD"),
                    new AirportCode("BCN"), T0, T0.plusHours(1))).isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new FlightLeg(new AirlineCode("IB"), new FlightNumber("1"),
                    new AirportCode("MAD"), new AirportCode("BCN"), null, T0)).isInstanceOf(NullPointerException.class);
        }

        @Test
        @DisplayName("exposes its duration (can be negative: validation decides, not the constructor)")
        void duration() {
            assertThat(leg("IB", "1", "MAD", "BCN", T0, Duration.ofMinutes(75)).duration())
                    .isEqualTo(Duration.ofMinutes(75));
            assertThat(new FlightLeg(new AirlineCode("IB"), new FlightNumber("1"), new AirportCode("MAD"),
                    new AirportCode("BCN"), T0, T0.minusHours(1)).duration()).isNegative();
        }
    }

    @Nested
    @DisplayName("Itinerary")
    class ItineraryShape {

        @Test
        @DisplayName("must have at least one leg")
        void rejectsEmpty() {
            assertThatThrownBy(() -> new Itinerary(List.of())).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new Itinerary(null)).isInstanceOf(NullPointerException.class);
        }

        @Test
        @DisplayName("rejects null legs")
        void rejectsNullLeg() {
            List<FlightLeg> legs = new ArrayList<>();
            legs.add(null);
            assertThatThrownBy(() -> new Itinerary(legs)).isInstanceOf(NullPointerException.class);
        }

        @Test
        @DisplayName("is immutable: later changes to the source list do not leak in")
        void defensiveCopy() {
            List<FlightLeg> legs = new ArrayList<>(direct().legs());
            Itinerary itinerary = new Itinerary(legs);
            legs.clear();
            assertThat(itinerary.legs()).hasSize(1);
            assertThatThrownBy(() -> itinerary.legs().clear()).isInstanceOf(UnsupportedOperationException.class);
        }

        @Test
        @DisplayName("derives origin, destination, departure date and stops from its legs")
        void derivedProperties() {
            Itinerary itinerary = oneStop();
            assertThat(itinerary.origin()).isEqualTo(new AirportCode("MAD"));
            assertThat(itinerary.destination()).isEqualTo(new AirportCode("JFK"));
            assertThat(itinerary.departureDate()).isEqualTo(LocalDate.of(2027, 1, 15));
            assertThat(itinerary.stops()).isEqualTo(1);
            assertThat(direct().stops()).isZero();
        }

        @Test
        @DisplayName("departure date is the local date at the origin, not the UTC date")
        void departureDateIsLocal() {
            // 00:30 local in Madrid (+01:00) is still the previous day in UTC.
            Itinerary itinerary = new Itinerary(List.of(leg("IB", "1", "MAD", "BCN",
                    java.time.OffsetDateTime.parse("2027-01-15T00:30:00+01:00"), Duration.ofHours(1))));
            assertThat(itinerary.departureDate()).isEqualTo(LocalDate.of(2027, 1, 15));
        }

        @Test
        @DisplayName("lists distinct carriers in travel order")
        void carriers() {
            assertThat(oneStop().carriers()).containsExactly(new AirlineCode("IB"), new AirlineCode("BA"));
        }

        @Test
        @DisplayName("computes layovers between consecutive legs")
        void layovers() {
            assertThat(oneStop().layovers()).containsExactly(Duration.ofMinutes(90));
            assertThat(direct().layovers()).isEmpty();
        }

        @Test
        @DisplayName("total travel time spans first departure to last arrival")
        void totalDuration() {
            assertThat(oneStop().totalDuration()).isEqualTo(Duration.ofMinutes(150 + 90 + 480));
        }
    }
}
