package com.ota.flights.infrastructure.json;

import com.ota.flights.application.job.ProviderOutcome;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.application.port.in.SearchPage;
import com.ota.flights.application.port.out.OfferChange;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.ProviderOffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.BETA;
import static com.ota.flights.application.Fixtures.CLOCK;
import static com.ota.flights.application.Fixtures.eur;
import static com.ota.flights.application.Fixtures.madJfk;
import static com.ota.flights.application.Fixtures.offer;
import static com.ota.flights.application.Fixtures.priced;
import static com.ota.flights.application.Fixtures.usd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("JSON codec")
class JsonCodecTest {

    private final ProviderOffer quote = offer(ALPHA, "A-1", madJfk(), usd("412.50"));

    @Nested
    @DisplayName("stored values")
    class Stored {

        @Test
        @DisplayName("legs round-trip with their original offsets")
        void legs() {
            var restored = JsonCodec.itinerary(JsonCodec.legs(quote.itinerary()));

            assertThat(restored).isEqualTo(quote.itinerary());
            assertThat(restored.legs().getFirst().departure().getOffset())
                    .isEqualTo(quote.itinerary().legs().getFirst().departure().getOffset());
        }

        @Test
        @DisplayName("an aggregated offer round-trips, amounts keeping their scale")
        void flightOffer() {
            FlightOffer offer = priced(quote);

            FlightOffer restored = JsonCodec.flightOffer(offer.id().value(), JsonCodec.flightOffer(offer));

            assertThat(restored).isEqualTo(offer);
            assertThat(restored.finalPrice().amount().scale()).isEqualTo(offer.finalPrice().amount().scale());
            assertThat(restored.selectedOffer().basePrice().amount()).hasToString("412.50");
        }

        @Test
        @DisplayName("a cached search page round-trips with its next cursor; it is not marked as cached")
        void searchPage() {
            SearchPage page = new SearchPage(List.of(priced(quote)), "next", false);

            assertThat(JsonCodec.searchPage(JsonCodec.searchPage(page))).isEqualTo(page);
            assertThat(JsonCodec.searchPage(JsonCodec.searchPage(new SearchPage(List.of(), null, true))))
                    .isEqualTo(new SearchPage(List.of(), null, false));
        }

        @Test
        @DisplayName("job outcomes round-trip, with and without an error")
        void outcomes() {
            var outcomes = List.of(ProviderOutcome.succeeded(ALPHA, 3, 1, Duration.ofMillis(250)),
                    ProviderOutcome.timedOut(BETA, Duration.ofSeconds(12)));

            assertThat(JsonCodec.outcomes(JsonCodec.outcomes(outcomes))).isEqualTo(outcomes);
        }
    }

    @Nested
    @DisplayName("messages")
    class Messages {

        private final OfferBatch batch = new OfferBatch(UUID.randomUUID(), UUID.randomUUID(), ALPHA, RouteKey.of(quote),
                "corr-1", List.of(quote), CLOCK.instant());

        @Test
        @DisplayName("an OfferBatch v1 round-trips exactly, empty and without a job")
        void offerBatch() {
            assertThat(JsonCodec.offerBatch(JsonCodec.offerBatch(batch))).isEqualTo(batch);
            OfferBatch empty = new OfferBatch(UUID.randomUUID(), null, ALPHA, RouteKey.of(quote), "corr-2", List.of(),
                    CLOCK.instant());
            assertThat(JsonCodec.offerBatch(JsonCodec.offerBatch(empty))).isEqualTo(empty);
            assertThat(JsonCodec.offerBatch(batch)).contains("\"schemaVersion\":1");
        }

        @Test
        @DisplayName("an OfferChange v1 round-trips with its change and causation ids")
        void offerChange() {
            FlightOffer offer = priced(quote);
            OfferChange change = new OfferChange(OfferChange.Type.UPDATED, offer.id(), RouteKey.of(offer),
                    CLOCK.instant(), eur("10.50"), offer.finalPrice());
            UUID changeId = UUID.randomUUID();
            UUID causation = UUID.randomUUID();

            assertThat(JsonCodec.offerChange(JsonCodec.offerChange(changeId, causation, change)))
                    .isEqualTo(new JsonCodec.PublishedChange(changeId, causation, change));
        }

        @Test
        @DisplayName("an unknown schema version is malformed")
        void unknownVersion() {
            String v2 = JsonCodec.offerBatch(batch).replace("\"schemaVersion\":1", "\"schemaVersion\":2");

            assertThatThrownBy(() -> JsonCodec.offerBatch(v2)).isInstanceOf(MalformedMessageException.class)
                    .hasMessageContaining("schemaVersion");
        }

        @Test
        @DisplayName("a batch violating OfferBatch invariants (an offer off its route) is malformed")
        void invariantViolation() {
            String offRoute = JsonCodec.offerBatch(batch).replace("\"destination\":\"JFK\",\"departureDate\"",
                    "\"destination\":\"BCN\",\"departureDate\"");

            assertThatThrownBy(() -> JsonCodec.offerBatch(offRoute)).isInstanceOf(MalformedMessageException.class);
        }

        @ParameterizedTest
        @ValueSource(strings = {"not json", "{}", "[]", "{\"schemaVersion\":1}", "{\"schemaVersion\":\"1\"}"})
        @DisplayName("anything that is not a valid message is malformed, never another exception")
        void garbage(String payload) {
            assertThatThrownBy(() -> JsonCodec.offerBatch(payload)).isInstanceOf(MalformedMessageException.class);
            assertThatThrownBy(() -> JsonCodec.offerChange(payload)).isInstanceOf(MalformedMessageException.class);
        }
    }
}
