package com.ota.flights.infrastructure.provider;

import com.ota.flights.application.port.out.ProviderResponse;
import com.ota.flights.domain.model.CabinClass;
import com.ota.flights.domain.model.FareAttributes;
import com.ota.flights.domain.model.ProviderOffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.OffsetDateTime;

import static com.ota.flights.infrastructure.provider.ProviderPayloads.MAD_JFK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Provider parsers (docs/providers/README.md)")
class ProviderParsersTest {

    @Nested
    @DisplayName("Mock-Alpha JSON")
    class Alpha {
        private final AlphaJsonParser parser = new AlphaJsonParser(ProviderClients.ALPHA);

        @Test
        @DisplayName("parses offers exactly: legs with offsets, exact decimal price, fare attributes")
        void parses() {
            ProviderResponse response = parser.parse(ProviderPayloads.ALPHA, MAD_JFK);

            ProviderOffer first = response.offers().getFirst();
            assertThat(first.providerOfferId()).isEqualTo("ALPHA-7f3a9c");
            assertThat(first.basePrice().amount()).hasToString("412.30");
            assertThat(first.basePrice().currency().getCurrencyCode()).isEqualTo("EUR");
            assertThat(first.fare()).isEqualTo(new FareAttributes(CabinClass.ECONOMY, 1, false));
            assertThat(first.itinerary().legs()).hasSize(2);
            assertThat(first.itinerary().legs().getFirst().departure())
                    .isEqualTo(OffsetDateTime.parse("2027-01-15T08:00:00+01:00"));
        }

        @Test
        @DisplayName("missing cabin/bags/refundable default to ECONOMY / 0 / false")
        void defaults() {
            ProviderOffer defaults = parser.parse(ProviderPayloads.ALPHA, MAD_JFK).offers().get(1);

            assertThat(defaults.fare()).isEqualTo(new FareAttributes(CabinClass.ECONOMY, 0, false));
        }

        @Test
        @DisplayName("a record without price, a time without offset and an off-route offer are counted, not fatal")
        void malformed() {
            ProviderResponse response = parser.parse(ProviderPayloads.ALPHA, MAD_JFK);

            assertThat(response.offers()).extracting(ProviderOffer::providerOfferId)
                    .containsExactly("ALPHA-7f3a9c", "ALPHA-defaults");
            assertThat(response.malformedRecords()).isEqualTo(3);
        }

        @Test
        @DisplayName("an empty list is a valid empty answer")
        void empty() {
            assertThat(parser.parse("[]", MAD_JFK)).isEqualTo(new ProviderResponse(java.util.List.of(), 0));
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "not json", "{\"offers\": []}", "42"})
        @DisplayName("a body that is not a JSON list is a protocol error")
        void protocolError(String body) {
            assertThatThrownBy(() -> parser.parse(body, MAD_JFK)).isInstanceOf(ProviderProtocolException.class);
        }
    }

    @Nested
    @DisplayName("Mock-Beta XML")
    class Beta {
        private final BetaXmlParser parser = new BetaXmlParser(ProviderClients.BETA);

        @Test
        @DisplayName("parses nested XML: zero-padded flight numbers normalized, USD price, cabin code mapped")
        void parses() {
            ProviderResponse response = parser.parse(ProviderPayloads.BETA, MAD_JFK);

            ProviderOffer offer = response.offers().getFirst();
            assertThat(offer.providerOfferId()).isEqualTo("BETA-000123");
            assertThat(offer.itinerary().legs().get(1).flightNumber().value()).isEqualTo("117");
            assertThat(offer.basePrice().amount()).hasToString("448.10");
            assertThat(offer.basePrice().currency().getCurrencyCode()).isEqualTo("USD");
            assertThat(offer.fare()).isEqualTo(new FareAttributes(CabinClass.BUSINESS, 2, true));
        }

        @Test
        @DisplayName("an unknown cabin code makes that itinerary malformed only")
        void malformed() {
            ProviderResponse response = parser.parse(ProviderPayloads.BETA, MAD_JFK);

            assertThat(response.offers()).hasSize(1);
            assertThat(response.malformedRecords()).isEqualTo(1);
        }

        @Test
        @DisplayName("an empty list is a valid empty answer")
        void empty() {
            String empty = "<AvailabilityResponse version=\"2.1\"><PricedItineraries/></AvailabilityResponse>";
            assertThat(parser.parse(empty, MAD_JFK).offers()).isEmpty();
        }

        @Test
        @DisplayName("a DOCTYPE (XXE attempt) is refused")
        void xxe() {
            String xxe = """
                    <?xml version="1.0"?>
                    <!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/passwd">]>
                    <AvailabilityResponse>&x;</AvailabilityResponse>""";

            assertThatThrownBy(() -> parser.parse(xxe, MAD_JFK)).isInstanceOf(ProviderProtocolException.class);
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "<html/>", "<AvailabilityResponse>"})
        @DisplayName("a body that is not an AvailabilityResponse document is a protocol error")
        void protocolError(String body) {
            assertThatThrownBy(() -> parser.parse(body, MAD_JFK)).isInstanceOf(ProviderProtocolException.class);
        }
    }

    @Nested
    @DisplayName("Mock-Gamma CSV stream")
    class Gamma {
        private final GammaCsvParser parser = new GammaCsvParser(ProviderClients.GAMMA);

        @Test
        @DisplayName("parses each line; a broken line is skipped and counted, the rest of the stream is kept")
        void parses() {
            ProviderResponse response = parser.parse(ProviderPayloads.GAMMA, MAD_JFK);

            assertThat(response.offers()).extracting(ProviderOffer::providerOfferId).containsExactly("G-55102", "G-55103");
            assertThat(response.malformedRecords()).isEqualTo(2);
            ProviderOffer first = response.offers().getFirst();
            assertThat(first.itinerary().legs().getFirst().departure())
                    .isEqualTo(OffsetDateTime.parse("2027-01-15T08:00+01:00"));
            assertThat(first.fare().refundable()).isFalse();
            assertThat(response.offers().get(1).fare()).isEqualTo(new FareAttributes(CabinClass.BUSINESS, 2, true));
        }

        @Test
        @DisplayName("a header-only body is a valid empty answer")
        void headerOnly() {
            assertThat(parser.parse(GammaCsvParser.HEADER + "\n", MAD_JFK).offers()).isEmpty();
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "G-1,1,EUR,ECONOMY,0,N,IB1:MAD-JFK:2027-01-15T08:00+01:00/2027-01-15T10:00-05:00"})
        @DisplayName("a body without the header is a protocol error")
        void noHeader(String body) {
            assertThatThrownBy(() -> parser.parse(body, MAD_JFK)).isInstanceOf(ProviderProtocolException.class);
        }

        @Test
        @DisplayName("the stream is capped like a buffered body: within the limit it is read, beyond it is a protocol error")
        void sizeCap() {
            int bodySize = ProviderPayloads.GAMMA.lines().mapToInt(l -> l.length() + 1).sum();
            assertThat(new GammaCsvParser(ProviderClients.GAMMA, bodySize).parse(ProviderPayloads.GAMMA, MAD_JFK)
                    .offers()).hasSize(2);

            GammaCsvParser.Stream stream = new GammaCsvParser(ProviderClients.GAMMA, bodySize - 1).stream(MAD_JFK);
            assertThatThrownBy(() -> ProviderPayloads.GAMMA.lines().forEach(stream::accept))
                    .isInstanceOf(ProviderProtocolException.class).hasMessageContaining("more than");
        }

        @Test
        @DisplayName("the default cap is the 16 MiB body limit of the buffered providers")
        void defaultCap() {
            assertThat(GammaCsvParser.DEFAULT_MAX_BYTES).isEqualTo(ProviderClients.MAX_BODY_BYTES);
        }
    }
}
