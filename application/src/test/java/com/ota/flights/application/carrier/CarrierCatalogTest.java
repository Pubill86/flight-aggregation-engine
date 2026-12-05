package com.ota.flights.application.carrier;

import com.ota.flights.domain.model.AirlineCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("CarrierCatalog: the carriers accepted as the search filter")
class CarrierCatalogTest {

    @Nested
    @DisplayName("a configured catalog")
    class Configured {

        private final CarrierCatalog catalog = CarrierCatalog.of(List.of("IB", "ux", "BA", "IB"));

        @Test
        @DisplayName("lists its codes once each, upper case and sorted")
        void lists() {
            assertThat(catalog.carriers()).containsExactly(new AirlineCode("BA"), new AirlineCode("IB"),
                    new AirlineCode("UX"));
        }

        @Test
        @DisplayName("supports a listed carrier, whatever the case of the request")
        void supported() {
            assertThat(catalog.isSupported(new AirlineCode("ib"))).isTrue();
        }

        @Test
        @DisplayName("does not support a carrier outside the list")
        void unsupported() {
            assertThat(catalog.isSupported(new AirlineCode("ZZ"))).isFalse();
        }

        @Test
        @DisplayName("rejects a malformed code in the configuration")
        void malformed() {
            assertThatThrownBy(() -> CarrierCatalog.of(List.of("IB", "IBE")))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("an unrestricted catalog (no list configured)")
    class Unrestricted {

        @Test
        @DisplayName("supports every carrier and lists none")
        void any() {
            CarrierCatalog catalog = CarrierCatalog.of(List.of());
            assertThat(catalog.isSupported(new AirlineCode("ZZ"))).isTrue();
            assertThat(catalog.carriers()).isEmpty();
        }
    }
}
