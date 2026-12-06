package com.ota.flights.application.search;

import com.ota.flights.application.cursor.CursorCodec;
import com.ota.flights.application.cursor.InvalidCursorException;
import com.ota.flights.application.fakes.InMemoryFlightOfferRepository;
import com.ota.flights.application.fakes.InMemorySearchCache;
import com.ota.flights.application.port.in.InvalidRequestException;
import com.ota.flights.application.port.in.SearchFlightsQuery;
import com.ota.flights.application.port.in.SearchPage;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.FlightOfferId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.BETA;
import static com.ota.flights.application.Fixtures.CLOCK;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.EUR;
import static com.ota.flights.application.Fixtures.SECRET;
import static com.ota.flights.application.Fixtures.T0;
import static com.ota.flights.application.Fixtures.eur;
import static com.ota.flights.application.Fixtures.madBcn;
import static com.ota.flights.application.Fixtures.airport;
import static com.ota.flights.application.Fixtures.madJfk;
import static com.ota.flights.application.Fixtures.offer;
import static com.ota.flights.application.Fixtures.priced;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.MAP;

@DisplayName("SearchFlightsService: validation, keyset pages, signed cursors, cache-aside")
class SearchFlightsServiceTest {

    private static final Duration TTL = Duration.ofSeconds(60);

    private InMemoryFlightOfferRepository repository;
    private InMemorySearchCache cache;
    private SearchFlightsService service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryFlightOfferRepository();
        cache = new InMemorySearchCache();
        service = new SearchFlightsService(repository, cache, new CursorCodec(SECRET), EUR, CLOCK, TTL);
        // 25 MAD-BCN offers, 5 distinct prices -> many ties; plus 1 MAD-JFK offer
        for (int i = 0; i < 25; i++) {
            repository.add(priced(offer(ALPHA, "A" + i, madBcn("IB", String.valueOf(100 + i), i), eur(String.valueOf(50 + i % 5)))));
        }
        repository.add(priced(offer(BETA, "B1", madJfk(), eur("400"))));
    }

    private static SearchFlightsQuery madBcnQuery() {
        return SearchFlightsQuery.route("MAD", "BCN", DAY);
    }

    @Nested
    @DisplayName("input validation (HTTP 400)")
    class Validation {

        @Test
        @DisplayName("collects every invalid field at once")
        void collectsAllErrors() {
            var query = new SearchFlightsQuery("MADRID", "B", null, new BigDecimal("-1"), "XXX", "IBERIA", "CHEAPEST", 0, null);
            assertThatThrownBy(() -> service.search(query))
                    .isInstanceOf(InvalidRequestException.class)
                    .extracting(e -> ((InvalidRequestException) e).fieldErrors(), MAP)
                    .containsOnlyKeys("origin", "destination", "maxPrice", "currency", "carrier", "sort", "pageSize");
        }

        @Test
        @DisplayName("origin equal to destination")
        void sameAirports() {
            assertThatThrownBy(() -> service.search(SearchFlightsQuery.route("MAD", "mad", DAY)))
                    .isInstanceOf(InvalidRequestException.class)
                    .extracting(e -> ((InvalidRequestException) e).fieldErrors(), MAP).containsKey("destination");
        }

        @Test
        @DisplayName("page size above the maximum")
        void pageSizeTooLarge() {
            assertThatThrownBy(() -> service.search(madBcnQuery().withPageSize(101)))
                    .isInstanceOf(InvalidRequestException.class);
        }

        @Test
        @DisplayName("an airport outside the catalog is rejected; a listed one is accepted")
        void unknownAirport() {
            var catalog = com.ota.flights.application.airport.AirportCatalog.of(List.of("MAD", "BCN"));
            var restricted = new SearchFlightsService(repository, cache, new CursorCodec(SECRET), EUR, CLOCK, TTL, catalog);
            var query = new SearchFlightsQuery("MAD", "XYZ", null, null, null, null, null, null, null);
            assertThatThrownBy(() -> restricted.search(query))
                    .isInstanceOf(InvalidRequestException.class)
                    .extracting(e -> ((InvalidRequestException) e).fieldErrors(), MAP)
                    .containsOnlyKeys("destination");
            assertThat(restricted.search(madBcnQuery()).items()).isNotEmpty();
            var same = new SearchFlightsQuery("XYZ", "XYZ", null, null, null, null, null, null, null);
            assertThatThrownBy(() -> restricted.search(same))
                    .extracting(e -> ((InvalidRequestException) e).fieldErrors(), MAP)
                    .as("as in aggregation: the unsupported airport is reported, not the equality")
                    .containsEntry("destination", com.ota.flights.application.airport.AirportCatalog.UNSUPPORTED);
        }

        @Test
        @DisplayName("airport codes in lower case match a restricted catalog")
        void lowerCaseAirport() {
            var catalog = com.ota.flights.application.airport.AirportCatalog.of(List.of("MAD", "BCN"));
            var restricted = new SearchFlightsService(repository, cache, new CursorCodec(SECRET), EUR, CLOCK, TTL, catalog);
            assertThat(restricted.search(SearchFlightsQuery.route("mad", "bcn", DAY)).items()).isNotEmpty();
        }

        @Test
        @DisplayName("a carrier outside the catalog is rejected; a listed one is accepted in any case")
        void unknownCarrier() {
            var restricted = new SearchFlightsService(repository, cache, new CursorCodec(SECRET), EUR, CLOCK, TTL,
                    com.ota.flights.application.airport.AirportCatalog.unrestricted(),
                    com.ota.flights.application.carrier.CarrierCatalog.of(List.of("IB", "UX")));
            var query = new SearchFlightsQuery("MAD", "BCN", DAY, null, null, "ZZ", null, null, null);
            assertThatThrownBy(() -> restricted.search(query))
                    .isInstanceOf(InvalidRequestException.class)
                    .extracting(e -> ((InvalidRequestException) e).fieldErrors(), MAP)
                    .containsExactly(java.util.Map.entry("carrier",
                            com.ota.flights.application.carrier.CarrierCatalog.UNSUPPORTED));
            var listed = new SearchFlightsQuery("MAD", "BCN", DAY, null, null, "ib", null, null, null);
            assertThat(restricted.search(listed)).isNotNull();
        }

        @Test
        @DisplayName("max price in a currency other than the selling currency (ADR-0003 §8)")
        void foreignCurrency() {
            var query = new SearchFlightsQuery("MAD", "BCN", DAY, new BigDecimal("100"), "USD", null, null, null, null);
            assertThatThrownBy(() -> service.search(query))
                    .isInstanceOf(InvalidRequestException.class)
                    .extracting(e -> ((InvalidRequestException) e).fieldErrors(), MAP).containsKey("currency");
        }

        @Test
        @DisplayName("currency without max price is rejected: it only qualifies maxPrice (ADR-0008)")
        void currencyWithoutMaxPrice() {
            var query = new SearchFlightsQuery("MAD", "BCN", DAY, null, "EUR", null, null, null, null);
            assertThatThrownBy(() -> service.search(query))
                    .isInstanceOf(InvalidRequestException.class)
                    .extracting(e -> ((InvalidRequestException) e).fieldErrors(), MAP)
                    .containsExactly(java.util.Map.entry("currency", "only allowed with maxPrice"));
            var withPrice = new SearchFlightsQuery("MAD", "BCN", DAY, new BigDecimal("100"), "eur", null, null, null, null);
            assertThat(service.search(withPrice)).isNotNull();
        }

        @Test
        @DisplayName("max price with more decimals than the selling currency allows")
        void maxPriceTooPrecise() {
            var query = new SearchFlightsQuery("MAD", "BCN", DAY, new BigDecimal("50.125"), null, null, null, null, null);
            assertThatThrownBy(() -> service.search(query))
                    .isInstanceOf(InvalidRequestException.class)
                    .extracting(e -> ((InvalidRequestException) e).fieldErrors(), MAP).containsKey("maxPrice");
        }

        @Test
        @DisplayName("max price decimals follow the selling currency: none for JPY")
        void maxPriceDecimalsOfZeroDecimalCurrency() {
            var yen = new SearchFlightsService(repository, cache, new CursorCodec(SECRET),
                    java.util.Currency.getInstance("JPY"), CLOCK, TTL);
            var fractional = new SearchFlightsQuery("MAD", "BCN", DAY, new BigDecimal("50.5"), null, null, null, null, null);
            assertThatThrownBy(() -> yen.search(fractional))
                    .isInstanceOf(InvalidRequestException.class)
                    .extracting(e -> ((InvalidRequestException) e).fieldErrors(), MAP).containsKey("maxPrice");
            // a route with no stored offers: the fake read model holds EUR prices only
            var whole = new SearchFlightsQuery("LIS", "OPO", DAY, new BigDecimal("50.00"), null, null, null, null, null);
            assertThatCode(() -> yen.search(whole)).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("max price above the upper bound, including huge exponents")
        void maxPriceTooLarge() {
            for (String value : List.of("1000000000.01", "1E+200000")) {
                var query = new SearchFlightsQuery(null, null, null, new BigDecimal(value), null, null, null, null, null);
                assertThatThrownBy(() -> service.search(query)).as(value)
                        .isInstanceOf(InvalidRequestException.class)
                        .extracting(e -> ((InvalidRequestException) e).fieldErrors(), MAP).containsKey("maxPrice");
            }
        }

        @Test
        @DisplayName("max price at the bounds, with trailing zeros or an exponent, is accepted")
        void maxPriceAtBounds() {
            for (String value : List.of("1000000000", "54.100", "1E+3", "0.01")) {
                var query = new SearchFlightsQuery("MAD", "BCN", DAY, new BigDecimal(value), null, null, null, null, null);
                assertThatCode(() -> service.search(query)).as(value).doesNotThrowAnyException();
            }
        }

        @Test
        @DisplayName("lower-case codes and sort names are accepted")
        void lenientCase() {
            var query = new SearchFlightsQuery("mad", "bcn", DAY, new BigDecimal("100000"), "eur", "ib", "price_desc", 5, null);
            assertThat(service.search(query).items()).hasSize(5);
        }
    }

    @Nested
    @DisplayName("keyset pagination")
    class Paging {

        @Test
        @DisplayName("first page: cheapest first, page size honoured, next cursor present")
        void firstPage() {
            SearchPage page = service.search(madBcnQuery().withPageSize(10));
            assertThat(page.items()).hasSize(10);
            assertThat(page.items()).extracting(o -> o.finalPrice().amount()).isSorted();
            assertThat(page.hasNext()).isTrue();
            assertThat(page.fromCache()).isFalse();
        }

        @Test
        @DisplayName("walking every page returns each offer exactly once, in order, and the last page has no cursor")
        void walkAll() {
            List<FlightOffer> seen = new ArrayList<>();
            SearchFlightsQuery query = madBcnQuery().withPageSize(7);
            SearchPage page;
            int pages = 0;
            do {
                page = service.search(query);
                seen.addAll(page.items());
                query = query.withCursor(page.nextCursor());
                pages++;
            } while (page.hasNext());

            assertThat(pages).isEqualTo(4); // 7 + 7 + 7 + 4
            assertThat(seen).hasSize(25).doesNotHaveDuplicates();
            assertThat(seen.stream().map(o -> o.finalPrice().amount()).toList()).isSorted();
        }

        @Test
        @DisplayName("exactly pageSize results: no next cursor (the +1 probe row is not returned)")
        void exactPage() {
            SearchPage page = service.search(madBcnQuery().withPageSize(25));
            assertThat(page.items()).hasSize(25);
            assertThat(page.hasNext()).isFalse();
        }

        @Test
        @DisplayName("descending sort pages from the most expensive")
        void descending() {
            var query = new SearchFlightsQuery("MAD", null, null, null, null, null, "PRICE_DESC", 3, null);
            SearchPage page = service.search(query);
            assertThat(page.items().getFirst().finalPrice()).isEqualTo(eur("420.00"));
            SearchPage next = service.search(query.withCursor(page.nextCursor()));
            assertThat(next.items().getFirst().finalPrice().amount())
                    .isLessThanOrEqualTo(page.items().getLast().finalPrice().amount());
        }

        @Test
        @DisplayName("a cursor reused with other filters is rejected")
        void cursorFromOtherFilters() {
            SearchPage page = service.search(madBcnQuery().withPageSize(5));
            var other = new SearchFlightsQuery("MAD", "BCN", DAY, new BigDecimal("52"), null, null, null, 5, page.nextCursor());
            assertThatThrownBy(() -> service.search(other)).isInstanceOf(InvalidCursorException.class);
        }

        @Test
        @DisplayName("page size may change between pages")
        void pageSizeChange() {
            SearchPage page = service.search(madBcnQuery().withPageSize(5));
            SearchPage next = service.search(madBcnQuery().withPageSize(20).withCursor(page.nextCursor()));
            assertThat(next.items()).hasSize(20).doesNotContainAnyElementsOf(page.items());
        }
    }

    @Nested
    @DisplayName("filters")
    class Filters {

        @Test
        @DisplayName("max price is inclusive on the final price")
        void maxPrice() {
            // prices 50..54 -> final 52.50, 53.55, 54.60, 55.65, 56.70
            var query = new SearchFlightsQuery("MAD", "BCN", DAY, new BigDecimal("53.55"), null, null, null, 100, null);
            assertThat(service.search(query).items()).hasSize(10)
                    .allSatisfy(o -> assertThat(o.finalPrice().amount()).isLessThanOrEqualTo(new BigDecimal("53.55")));
        }

        @Test
        @DisplayName("carrier matches any leg of the itinerary")
        void carrier() {
            var query = new SearchFlightsQuery(null, null, null, null, null, "BA", null, null, null);
            assertThat(service.search(query).items()).singleElement()
                    .satisfies(o -> assertThat(o.itinerary().destination().value()).isEqualTo("JFK"));
        }

        @Test
        @DisplayName("departed offers are never returned")
        void departed() {
            Clock afterDeparture = Clock.fixed(T0.plusMinutes(10).toInstant(), ZoneOffset.UTC);
            var late = new SearchFlightsService(repository, cache, new CursorCodec(SECRET), EUR, afterDeparture, TTL);
            // offers 0..10 have departed (each leaves i minutes after T0)
            assertThat(late.search(madBcnQuery().withPageSize(100)).items()).hasSize(14);
        }

        @Test
        @DisplayName("an empty result is a valid page without cursor")
        void empty() {
            SearchPage page = service.search(SearchFlightsQuery.route("BCN", "MAD", LocalDate.of(2027, 2, 1)));
            assertThat(page.items()).isEmpty();
            assertThat(page.hasNext()).isFalse();
        }
    }

    @Nested
    @DisplayName("cache-aside")
    class Caching {

        @Test
        @DisplayName("an identical query is served from the cache without hitting the repository")
        void cacheHit() {
            service.search(madBcnQuery());
            SearchPage second = service.search(madBcnQuery());
            assertThat(repository.searchCalls).isEqualTo(1);
            assertThat(second.fromCache()).isTrue();
            assertThat(cache.lastTtl).isEqualTo(TTL);
        }

        @Test
        @DisplayName("a page read from the database before an eviction of its route is not cached after it")
        void evictionDuringSearch() {
            repository.duringSearch = () -> cache.evictRoutes(List.of(new RouteKey(airport("MAD"), airport("BCN"), DAY)));

            service.search(madBcnQuery());

            assertThat(cache.entries).as("the page may predate the ingestion that evicted it").isEmpty();
            repository.duringSearch = () -> { };
            service.search(madBcnQuery());
            assertThat(cache.entries).as("the next search caches normally").hasSize(1);
        }

        @Test
        @DisplayName("different pages are different cache entries")
        void pagesAreSeparateEntries() {
            SearchPage first = service.search(madBcnQuery().withPageSize(5));
            service.search(madBcnQuery().withPageSize(5).withCursor(first.nextCursor()));
            assertThat(cache.entries).hasSize(2);
        }

        @Test
        @DisplayName("route keys start with the route prefix so ingestion can evict them")
        void routePrefixedKeys() {
            service.search(madBcnQuery());
            assertThat(cache.entries.keySet()).allMatch(k -> k.startsWith("search:v1:MAD:BCN:2027-01-15:"));
        }

        @Test
        @DisplayName("a cache outage degrades to an uncached search instead of failing")
        void cacheDown() {
            cache.down = true;
            assertThat(service.search(madBcnQuery()).items()).isNotEmpty();
            assertThat(service.search(madBcnQuery()).fromCache()).isFalse();
        }

        @Test
        @DisplayName("after a failed cache read the page is served but not written: there is no version to guard it")
        void noPutAfterFailedLookup() {
            cache.lookupFails = true;

            assertThat(service.search(madBcnQuery()).items()).isNotEmpty();
            assertThat(cache.putCalls).isZero();
        }
    }

    @Nested
    @DisplayName("get by id")
    class GetById {

        @Test
        @DisplayName("returns the stored offer")
        void found() {
            FlightOffer any = repository.rows.values().iterator().next();
            assertThat(service.get(any.id())).contains(any);
        }

        @Test
        @DisplayName("returns empty for an unknown id")
        void notFound() {
            assertThat(service.get(new FlightOfferId(UUID.randomUUID()))).isEmpty();
        }

        @Test
        @DisplayName("returns empty for an offer whose first leg has departed, as search does")
        void departed() {
            FlightOffer atT0 = priced(offer(ALPHA, "DEP", madBcn("IB", "900", 0), eur("70")));
            repository.add(atT0);
            Clock atDeparture = Clock.fixed(T0.toInstant(), ZoneOffset.UTC);
            Clock oneMinuteBefore = Clock.fixed(T0.minusMinutes(1).toInstant(), ZoneOffset.UTC);

            assertThat(new SearchFlightsService(repository, cache, new CursorCodec(SECRET), EUR, oneMinuteBefore, TTL)
                    .get(atT0.id())).as("still to depart").contains(atT0);
            assertThat(new SearchFlightsService(repository, cache, new CursorCodec(SECRET), EUR, atDeparture, TTL)
                    .get(atT0.id())).as("departing now counts as departed, as in search").isEmpty();
        }
    }
}
