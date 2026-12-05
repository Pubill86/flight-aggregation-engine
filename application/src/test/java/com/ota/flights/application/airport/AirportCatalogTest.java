package com.ota.flights.application.airport;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.ota.flights.application.Fixtures.airport;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("AirportCatalog: the airports accepted as origin or destination")
class AirportCatalogTest {

    @Nested
    @DisplayName("a configured catalog")
    class Configured {

        private final AirportCatalog catalog = AirportCatalog.of(List.of("MAD", "jfk", "BCN", "MAD"));

        @Test
        @DisplayName("lists its codes once each, upper case and sorted")
        void lists() {
            assertThat(catalog.airports()).containsExactly(airport("BCN"), airport("JFK"), airport("MAD"));
        }

        @Test
        @DisplayName("supports a listed airport")
        void supported() {
            assertThat(catalog.isSupported(airport("JFK"))).isTrue();
        }

        @Test
        @DisplayName("does not support an airport outside the list")
        void unsupported() {
            assertThat(catalog.isSupported(airport("XYZ"))).isFalse();
        }

        @Test
        @DisplayName("rejects a malformed code in the configuration")
        void malformed() {
            assertThatThrownBy(() -> AirportCatalog.of(List.of("MAD", "MADRID")))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("an unrestricted catalog (no list configured)")
    class Unrestricted {

        @Test
        @DisplayName("supports every airport and lists none")
        void any() {
            AirportCatalog catalog = AirportCatalog.of(List.of());
            assertThat(catalog.isSupported(airport("XYZ"))).isTrue();
            assertThat(catalog.airports()).isEmpty();
            assertThat(AirportCatalog.unrestricted().isSupported(airport("ABC"))).isTrue();
        }
    }
}
