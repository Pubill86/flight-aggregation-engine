package com.ota.flights.domain.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Identifier value objects")
class CodesTest {

    @Nested
    @DisplayName("AirportCode (IATA, 3 letters)")
    class AirportCodeTest {

        @Test
        @DisplayName("accepts a 3-letter code and normalizes case and whitespace")
        void normalizes() {
            assertThat(new AirportCode(" mad ").value()).isEqualTo("MAD");
            assertThat(new AirportCode("mad")).isEqualTo(new AirportCode("MAD"));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"MA", "MADR", "M4D", "M-D", "   "})
        @DisplayName("rejects anything that is not exactly 3 letters")
        void rejectsInvalid(String raw) {
            assertThatThrownBy(() -> new AirportCode(raw)).isInstanceOf(RuntimeException.class);
        }
    }

    @Nested
    @DisplayName("AirlineCode (IATA, 2 alphanumerics, at least one letter)")
    class AirlineCodeTest {

        @ParameterizedTest
        @CsvSource({"ib,IB", "U2,U2", "3k,3K", " ba ,BA"})
        @DisplayName("accepts IATA designators and upper-cases them")
        void accepts(String raw, String expected) {
            assertThat(new AirlineCode(raw).value()).isEqualTo(expected);
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"I", "IBE", "12", "I-", "  "})
        @DisplayName("rejects missing, wrong-length, all-digit or symbol codes")
        void rejectsInvalid(String raw) {
            assertThatThrownBy(() -> new AirlineCode(raw)).isInstanceOf(RuntimeException.class);
        }
    }

    @Nested
    @DisplayName("FlightNumber (1-4 digits + optional suffix letter)")
    class FlightNumberTest {

        @ParameterizedTest
        @CsvSource({"123,123", "0123,123", "0007,7", "12a,12A", " 9999 ,9999", "0100,100"})
        @DisplayName("strips leading zeros and upper-cases the suffix so providers compare equal")
        void normalizes(String raw, String expected) {
            assertThat(new FlightNumber(raw).value()).isEqualTo(expected);
        }

        @Test
        @DisplayName("zero-padded and unpadded numbers are equal")
        void paddedEqualsUnpadded() {
            assertThat(new FlightNumber("0123")).isEqualTo(new FlightNumber("123"));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"0", "0000", "12345", "A12", "12AB", "1 2", "-1"})
        @DisplayName("rejects zero, too long, leading letters or garbage")
        void rejectsInvalid(String raw) {
            assertThatThrownBy(() -> new FlightNumber(raw)).isInstanceOf(RuntimeException.class);
        }
    }

    @Nested
    @DisplayName("ProviderId")
    class ProviderIdTest {

        @Test
        @DisplayName("is case-insensitive and trimmed")
        void normalizes() {
            assertThat(new ProviderId(" Mock-Alpha ").value()).isEqualTo("mock-alpha");
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"  ", "mock alpha", "mock_alpha!", "-alpha"})
        @DisplayName("rejects blank or non slug-like values")
        void rejectsInvalid(String raw) {
            assertThatThrownBy(() -> new ProviderId(raw)).isInstanceOf(RuntimeException.class);
        }
    }
}
