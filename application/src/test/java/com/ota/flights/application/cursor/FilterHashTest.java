package com.ota.flights.application.cursor;

import com.ota.flights.domain.model.AirlineCode;
import com.ota.flights.domain.search.SearchCriteria;
import com.ota.flights.domain.search.SortOrder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.airport;
import static com.ota.flights.application.Fixtures.eur;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("FilterHash binds a cursor to its filters")
class FilterHashTest {

    private static SearchCriteria.Builder base() {
        return SearchCriteria.builder().origin(airport("MAD")).destination(airport("JFK")).departureDate(DAY)
                .maxPrice(eur("300")).carrier(new AirlineCode("IB"));
    }

    @Test
    @DisplayName("is 16 lower-case hex chars and stable for equal filters")
    void stable() {
        assertThat(FilterHash.of(base().build())).matches("[0-9a-f]{16}").isEqualTo(FilterHash.of(base().build()));
    }

    @Test
    @DisplayName("ignores page size (clients may change it between pages)")
    void ignoresPageSize() {
        assertThat(FilterHash.of(base().pageSize(5).build())).isEqualTo(FilterHash.of(base().pageSize(50).build()));
    }

    @Test
    @DisplayName("ignores BigDecimal scale of max price")
    void ignoresScale() {
        assertThat(FilterHash.of(base().maxPrice(eur("300.00")).build())).isEqualTo(FilterHash.of(base().build()));
    }

    @Test
    @DisplayName("changes when any filter or the sort changes")
    void sensitive() {
        String h = FilterHash.of(base().build());
        assertThat(FilterHash.of(base().carrier(new AirlineCode("BA")).build())).isNotEqualTo(h);
        assertThat(FilterHash.of(base().maxPrice(eur("301")).build())).isNotEqualTo(h);
        assertThat(FilterHash.of(base().maxPrice(null).build())).isNotEqualTo(h);
        assertThat(FilterHash.of(base().departureDate(DAY.plusDays(1)).build())).isNotEqualTo(h);
        assertThat(FilterHash.of(base().sort(SortOrder.PRICE_DESC).build())).isNotEqualTo(h);
        assertThat(FilterHash.of(base().origin(null).build())).isNotEqualTo(h);
    }
}
