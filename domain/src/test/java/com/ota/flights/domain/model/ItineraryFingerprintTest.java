package com.ota.flights.domain.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;

import static com.ota.flights.domain.TestData.T0;
import static com.ota.flights.domain.TestData.direct;
import static com.ota.flights.domain.TestData.eur;
import static com.ota.flights.domain.TestData.leg;
import static com.ota.flights.domain.TestData.offer;
import static com.ota.flights.domain.TestData.oneStop;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("ItineraryFingerprint (ADR-0002)")
class ItineraryFingerprintTest {

    @Test
    @DisplayName("canonical form is versioned, upper-case, zero-stripped and in UTC")
    void canonicalForm() {
        Itinerary itinerary = new Itinerary(List.of(
                leg("ib", "0123", "mad", "bcn", OffsetDateTime.parse("2027-01-15T10:15:00+01:00"), Duration.ofHours(1))));
        assertThat(ItineraryFingerprint.canonicalForm(itinerary))
                .isEqualTo("v1|IB|123|MAD|BCN|2027-01-15T09:15:00Z");
    }

    @Test
    @DisplayName("multi-leg canonical form joins legs in travel order with ';'")
    void multiLegCanonicalForm() {
        assertThat(ItineraryFingerprint.canonicalForm(oneStop())).isEqualTo(
                "v1|IB|3170|MAD|LHR|2027-01-15T07:00:00Z;BA|117|LHR|JFK|2027-01-15T11:00:00Z");
    }

    @Test
    @DisplayName("is the lower-case hex SHA-256 of the canonical form")
    void isSha256OfCanonicalForm() throws Exception {
        String expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(ItineraryFingerprint.canonicalForm(direct()).getBytes(StandardCharsets.UTF_8)));
        assertThat(ItineraryFingerprint.of(direct()).value()).isEqualTo(expected).hasSize(64);
    }

    @Test
    @DisplayName("golden value: the persisted fingerprint must never change silently")
    void goldenValue() {
        // v1|IB|3001|MAD|BCN|2027-01-15T07:00:00Z — changing this requires a new canonical version + backfill.
        assertThat(ItineraryFingerprint.of(direct()).value())
                .isEqualTo("c2da44559d981c3b8ff0596272c8becf39b77be3acf608e06e321695ff00a512");
    }

    @Test
    @DisplayName("is deterministic for equal itineraries")
    void deterministic() {
        assertThat(ItineraryFingerprint.of(direct())).isEqualTo(ItineraryFingerprint.of(direct()));
    }

    @Test
    @DisplayName("is independent of provider identity and price")
    void independentOfProviderAndPrice() {
        ProviderOffer a = offer("mock-alpha", "A-1", direct(), eur("100"));
        ProviderOffer b = offer("mock-beta", "B-99", direct(), eur("250"));
        assertThat(a.fingerprint()).isEqualTo(b.fingerprint());
    }

    @Test
    @DisplayName("same instant expressed with different UTC offsets gives the same fingerprint")
    void offsetIndependent() {
        Itinerary local = new Itinerary(List.of(
                leg("IB", "1", "MAD", "BCN", OffsetDateTime.parse("2027-01-15T10:15:00+01:00"), Duration.ofHours(1))));
        Itinerary utc = new Itinerary(List.of(
                leg("IB", "1", "MAD", "BCN", OffsetDateTime.parse("2027-01-15T09:15:00Z"), Duration.ofHours(1))));
        assertThat(ItineraryFingerprint.of(local)).isEqualTo(ItineraryFingerprint.of(utc));
    }

    @Test
    @DisplayName("zero-padded flight numbers from different providers give the same fingerprint")
    void paddingIndependent() {
        Itinerary padded = new Itinerary(List.of(leg("IB", "0042", "MAD", "BCN", T0, Duration.ofHours(1))));
        Itinerary plain = new Itinerary(List.of(leg("IB", "42", "MAD", "BCN", T0, Duration.ofHours(1))));
        assertThat(ItineraryFingerprint.of(padded)).isEqualTo(ItineraryFingerprint.of(plain));
    }

    @Test
    @DisplayName("arrival time is not part of the identity")
    void arrivalIgnored() {
        Itinerary a = new Itinerary(List.of(leg("IB", "1", "MAD", "BCN", T0, Duration.ofMinutes(75))));
        Itinerary b = new Itinerary(List.of(leg("IB", "1", "MAD", "BCN", T0, Duration.ofMinutes(80))));
        assertThat(ItineraryFingerprint.of(a)).isEqualTo(ItineraryFingerprint.of(b));
    }

    @Test
    @DisplayName("seconds and sub-seconds are ignored: schedules are minute-precise")
    void minutePrecision() {
        Itinerary withSeconds = new Itinerary(List.of(
                leg("IB", "3001", "MAD", "BCN", T0.plusSeconds(30).plusNanos(1_000_000), Duration.ofMinutes(75))));
        assertThat(ItineraryFingerprint.of(withSeconds)).isEqualTo(ItineraryFingerprint.of(direct()));
    }

    @Test
    @DisplayName("differs when the departure time differs")
    void departureMatters() {
        Itinerary later = new Itinerary(List.of(leg("IB", "3001", "MAD", "BCN", T0.plusMinutes(5), Duration.ofMinutes(75))));
        assertThat(ItineraryFingerprint.of(later)).isNotEqualTo(ItineraryFingerprint.of(direct()));
    }

    @Test
    @DisplayName("differs when carrier, flight number or airports differ")
    void identityFieldsMatter() {
        ItineraryFingerprint base = ItineraryFingerprint.of(direct());
        Duration d = Duration.ofMinutes(75);
        assertThat(ItineraryFingerprint.of(new Itinerary(List.of(leg("VY", "3001", "MAD", "BCN", T0, d))))).isNotEqualTo(base);
        assertThat(ItineraryFingerprint.of(new Itinerary(List.of(leg("IB", "3002", "MAD", "BCN", T0, d))))).isNotEqualTo(base);
        assertThat(ItineraryFingerprint.of(new Itinerary(List.of(leg("IB", "3001", "MAD", "BIO", T0, d))))).isNotEqualTo(base);
        assertThat(ItineraryFingerprint.of(new Itinerary(List.of(leg("IB", "3001", "TOJ", "BCN", T0, d))))).isNotEqualTo(base);
    }

    @Test
    @DisplayName("preserves leg order: the same legs in another order are a different itinerary")
    void orderMatters() {
        Itinerary itinerary = oneStop();
        Itinerary reversed = new Itinerary(itinerary.legs().reversed());
        assertThat(ItineraryFingerprint.of(reversed)).isNotEqualTo(ItineraryFingerprint.of(itinerary));
    }

    @Test
    @DisplayName("a connection is not the same as a direct flight on the first leg")
    void connectionMatters() {
        Itinerary firstLegOnly = new Itinerary(List.of(oneStop().legs().getFirst()));
        assertThat(ItineraryFingerprint.of(firstLegOnly)).isNotEqualTo(ItineraryFingerprint.of(oneStop()));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"abc", "gggggggggggggggggggggggggggggggggggggggggggggggggggggggggggggggg", "ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789"})
    @DisplayName("value must be 64 lower-case hex chars")
    void rejectsInvalidValue(String raw) {
        assertThatThrownBy(() -> new ItineraryFingerprint(raw)).isInstanceOf(RuntimeException.class);
    }
}
