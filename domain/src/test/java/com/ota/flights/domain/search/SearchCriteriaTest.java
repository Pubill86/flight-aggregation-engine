package com.ota.flights.domain.search;

import com.ota.flights.domain.model.AirlineCode;
import com.ota.flights.domain.model.AirportCode;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.domain.model.Itinerary;
import com.ota.flights.domain.pricing.FixedExchangeRates;
import com.ota.flights.domain.pricing.PricingPolicy;
import com.ota.flights.domain.pricing.PricingService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static com.ota.flights.domain.TestData.EUR;
import static com.ota.flights.domain.TestData.T0;
import static com.ota.flights.domain.TestData.leg;
import static com.ota.flights.domain.TestData.USD;
import static com.ota.flights.domain.TestData.direct;
import static com.ota.flights.domain.TestData.eur;
import static com.ota.flights.domain.TestData.money;
import static com.ota.flights.domain.TestData.offer;
import static com.ota.flights.domain.TestData.oneStop;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("SearchCriteria, SortOrder and SearchCursor (ADR-0004)")
class SearchCriteriaTest {

    private final PricingService pricing = new PricingService(PricingPolicy.defaults(EUR),
            new FixedExchangeRates(EUR, Map.of()));

    private FlightOffer directAt(String price) {
        return pricing.price(offer("mock-alpha", "A-" + price, direct(), eur(price)), 1);
    }

    private final FlightOffer madBcn = directAt("100");     // 105.00, IB, 2027-01-15
    private final FlightOffer madJfk = pricing.price(offer("mock-beta", "B1", oneStop(), eur("400")), 1); // 420.00, IB+BA

    @Nested
    @DisplayName("construction")
    class Construction {

        @Test
        @DisplayName("all filters are optional; defaults are price ascending, 20 per page")
        void defaults() {
            SearchCriteria c = SearchCriteria.builder().build();
            assertThat(c.sort()).isEqualTo(SortOrder.PRICE_ASC);
            assertThat(c.pageSize()).isEqualTo(20);
            assertThat(c.cursor()).isNull();
        }

        @Test
        @DisplayName("page size must be within 1..100")
        void pageSizeBounds() {
            assertThat(SearchCriteria.builder().pageSize(1).build().pageSize()).isEqualTo(1);
            assertThat(SearchCriteria.builder().pageSize(100).build().pageSize()).isEqualTo(100);
            assertThatThrownBy(() -> SearchCriteria.builder().pageSize(0).build()).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> SearchCriteria.builder().pageSize(101).build()).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("origin and destination cannot be the same")
        void sameOriginDestination() {
            assertThatThrownBy(() -> SearchCriteria.builder().origin(new AirportCode("MAD"))
                    .destination(new AirportCode("MAD")).build()).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("max price must be positive")
        void maxPricePositive() {
            assertThatThrownBy(() -> SearchCriteria.builder().maxPrice(eur("0")).build())
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("a cursor must belong to the same sort order")
        void cursorSortMustMatch() {
            SearchCursor cursor = SearchCursor.after(madBcn, SortOrder.PRICE_DESC);
            assertThatThrownBy(() -> SearchCriteria.builder().sort(SortOrder.PRICE_ASC).cursor(cursor).build())
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("filter semantics")
    class Matching {

        @Test
        @DisplayName("no filters match everything")
        void noFilters() {
            SearchCriteria c = SearchCriteria.builder().build();
            assertThat(c.matches(madBcn)).isTrue();
            assertThat(c.matches(madJfk)).isTrue();
        }

        @Test
        @DisplayName("origin and destination match the itinerary ends, not intermediate stops")
        void originDestination() {
            assertThat(SearchCriteria.builder().origin(new AirportCode("MAD")).destination(new AirportCode("JFK"))
                    .build().matches(madJfk)).isTrue();
            assertThat(SearchCriteria.builder().destination(new AirportCode("LHR")).build().matches(madJfk)).isFalse();
        }

        @Test
        @DisplayName("departure date is the local date at the origin")
        void departureDate() {
            assertThat(SearchCriteria.builder().departureDate(LocalDate.of(2027, 1, 15)).build().matches(madBcn)).isTrue();
            assertThat(SearchCriteria.builder().departureDate(LocalDate.of(2027, 1, 16)).build().matches(madBcn)).isFalse();
        }

        @Test
        @DisplayName("max price is inclusive and compares the final (marked-up) price")
        void maxPrice() {
            assertThat(SearchCriteria.builder().maxPrice(eur("105.00")).build().matches(madBcn)).isTrue();
            assertThat(SearchCriteria.builder().maxPrice(eur("104.99")).build().matches(madBcn)).isFalse();
        }

        @Test
        @DisplayName("max price in another currency than the offer is a programming error")
        void maxPriceCurrencyMismatch() {
            SearchCriteria c = SearchCriteria.builder().maxPrice(money("500", USD)).build();
            assertThatThrownBy(() -> c.matches(madBcn)).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("carrier matches if any leg is operated by it")
        void carrier() {
            assertThat(SearchCriteria.builder().carrier(new AirlineCode("BA")).build().matches(madJfk)).isTrue();
            assertThat(SearchCriteria.builder().carrier(new AirlineCode("BA")).build().matches(madBcn)).isFalse();
        }
    }

    @Nested
    @DisplayName("keyset ordering and cursor")
    class Keyset {

        @Test
        @DisplayName("price ascending ties are broken by offer id, giving a total order")
        void totalOrder() {
            FlightOffer a = directAt("100");
            FlightOffer b = pricing.price(offer("mock-beta", "X", oneStop(), eur("100")), 1);
            Comparator<FlightOffer> order = SortOrder.PRICE_ASC.comparator();
            assertThat(order.compare(a, b)).isNotZero();
            assertThat(Integer.signum(order.compare(a, b))).isEqualTo(-Integer.signum(order.compare(b, a)));
        }

        @Test
        @DisplayName("a cursor admits only rows strictly after it in sort order")
        void cursorAdmits() {
            SearchCursor cursor = SearchCursor.after(madBcn, SortOrder.PRICE_ASC);
            assertThat(cursor.admits(madBcn)).isFalse();
            assertThat(cursor.admits(madJfk)).isTrue();
            assertThat(SearchCursor.after(madJfk, SortOrder.PRICE_ASC).admits(madBcn)).isFalse();
            assertThat(SearchCursor.after(madJfk, SortOrder.PRICE_DESC).admits(madBcn)).isTrue();
        }

        @Test
        @DisplayName("paging through with cursors visits every row exactly once, even with equal prices")
        void walkAllPages() {
            // 57 distinct itineraries sharing only 5 distinct prices: many ties.
            List<FlightOffer> all = new ArrayList<>();
            for (int i = 0; i < 57; i++) {
                Itinerary it = new Itinerary(List.of(leg("IB", String.valueOf(100 + i), "MAD", "BCN", T0, Duration.ofHours(1))));
                all.add(pricing.price(offer("mock-alpha", "A" + i, it, eur(String.valueOf(100 + i % 5))), 1));
            }
            assertThat(all.stream().map(FlightOffer::id).distinct()).hasSize(57);
            List<FlightOffer> sorted = all.stream().sorted(SortOrder.PRICE_ASC.comparator()).toList();

            List<FlightOffer> visited = new ArrayList<>();
            SearchCursor cursor = null;
            while (true) {
                SearchCursor c = cursor;
                List<FlightOffer> page = sorted.stream().filter(o -> c == null || c.admits(o)).limit(10).toList();
                if (page.isEmpty()) {
                    break;
                }
                visited.addAll(page);
                cursor = SearchCursor.after(page.getLast(), SortOrder.PRICE_ASC);
            }
            assertThat(visited).containsExactlyElementsOf(sorted);
        }

        @Test
        @DisplayName("PRICE_DESC paging also visits every row exactly once")
        void walkAllPagesDescending() {
            List<FlightOffer> all = new ArrayList<>();
            for (int i = 0; i < 43; i++) {
                Itinerary it = new Itinerary(List.of(leg("VY", String.valueOf(200 + i), "MAD", "BCN", T0, Duration.ofHours(1))));
                all.add(pricing.price(offer("mock-beta", "B" + i, it, eur(String.valueOf(50 + i % 3))), 1));
            }
            List<FlightOffer> sorted = all.stream().sorted(SortOrder.PRICE_DESC.comparator()).toList();
            assertThat(sorted.getFirst().finalPrice().amount()).isGreaterThan(sorted.getLast().finalPrice().amount());

            List<FlightOffer> visited = new ArrayList<>();
            SearchCursor cursor = null;
            while (true) {
                SearchCursor c = cursor;
                List<FlightOffer> page = sorted.stream().filter(o -> c == null || c.admits(o)).limit(7).toList();
                if (page.isEmpty()) {
                    break;
                }
                visited.addAll(page);
                cursor = SearchCursor.after(page.getLast(), SortOrder.PRICE_DESC);
            }
            assertThat(visited).containsExactlyElementsOf(sorted);
        }

        @Test
        @DisplayName("FlightOfferId orders as unsigned bytes, like PostgreSQL uuid (not Java's signed UUID order)")
        void offerIdOrderingMatchesPostgres() {
            FlightOfferId low = FlightOfferId.parse("7fffffff-ffff-8fff-bfff-ffffffffffff");
            FlightOfferId high = FlightOfferId.parse("80000000-0000-8000-8000-000000000000");
            assertThat(low.compareTo(high)).isNegative();
            assertThat(high.compareTo(low)).isPositive();
            // Java's UUID.compareTo is signed and would say the opposite:
            assertThat(low.value().compareTo(high.value())).isPositive();
        }

        @Test
        @DisplayName("cursor validates its parts")
        void cursorInvariants() {
            assertThatThrownBy(() -> new SearchCursor(SortOrder.PRICE_ASC, new BigDecimal("-1"), madBcn.id()))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new SearchCursor(null, BigDecimal.ONE, madBcn.id()))
                    .isInstanceOf(NullPointerException.class);
        }
    }
}
