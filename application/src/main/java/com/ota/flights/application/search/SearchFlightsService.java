package com.ota.flights.application.search;

import com.ota.flights.application.airport.AirportCatalog;
import com.ota.flights.application.carrier.CarrierCatalog;
import com.ota.flights.application.cursor.CursorCodec;
import com.ota.flights.application.cursor.FilterHash;
import com.ota.flights.application.port.in.GetFlightOfferUseCase;
import com.ota.flights.application.port.in.InvalidRequestException;
import com.ota.flights.application.port.in.SearchFlightsQuery;
import com.ota.flights.application.port.in.SearchFlightsUseCase;
import com.ota.flights.application.port.in.SearchPage;
import com.ota.flights.application.port.out.FlightOfferRepository;
import com.ota.flights.application.port.out.SearchCachePort;
import com.ota.flights.domain.model.AirlineCode;
import com.ota.flights.domain.model.AirportCode;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.domain.model.Money;
import com.ota.flights.domain.search.SearchCriteria;
import com.ota.flights.domain.search.SearchCursor;
import com.ota.flights.domain.search.SortOrder;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Search and lookup over the aggregated read model, cache-aside with keyset pagination (ADR-0004, ADR-0007). */
public final class SearchFlightsService implements SearchFlightsUseCase, GetFlightOfferUseCase {

    /** Highest accepted {@code maxPrice}, in the selling currency. */
    public static final BigDecimal MAX_PRICE = new BigDecimal("1000000000");

    private static final Logger LOG = Logger.getLogger(SearchFlightsService.class.getName());

    private final FlightOfferRepository repository;
    private final SearchCachePort cache;
    private final CursorCodec cursorCodec;
    private final Currency sellingCurrency;
    private final Clock clock;
    private final Duration cacheTtl;
    private final AirportCatalog airports;
    private final CarrierCatalog carriers;

    public SearchFlightsService(FlightOfferRepository repository, SearchCachePort cache, CursorCodec cursorCodec,
                                Currency sellingCurrency, Clock clock, Duration cacheTtl) {
        this(repository, cache, cursorCodec, sellingCurrency, clock, cacheTtl, AirportCatalog.unrestricted());
    }

    public SearchFlightsService(FlightOfferRepository repository, SearchCachePort cache, CursorCodec cursorCodec,
                                Currency sellingCurrency, Clock clock, Duration cacheTtl, AirportCatalog airports) {
        this(repository, cache, cursorCodec, sellingCurrency, clock, cacheTtl, airports, CarrierCatalog.unrestricted());
    }

    public SearchFlightsService(FlightOfferRepository repository, SearchCachePort cache, CursorCodec cursorCodec,
                                Currency sellingCurrency, Clock clock, Duration cacheTtl, AirportCatalog airports,
                                CarrierCatalog carriers) {
        this.carriers = Objects.requireNonNull(carriers, "carriers");
        this.airports = Objects.requireNonNull(airports, "airports");
        this.repository = Objects.requireNonNull(repository, "repository");
        this.cache = Objects.requireNonNull(cache, "cache");
        this.cursorCodec = Objects.requireNonNull(cursorCodec, "cursorCodec");
        this.sellingCurrency = Objects.requireNonNull(sellingCurrency, "sellingCurrency");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.cacheTtl = Objects.requireNonNull(cacheTtl, "cacheTtl");
        if (!cacheTtl.isPositive()) {
            throw new IllegalArgumentException("cacheTtl must be positive");
        }
    }

    @Override
    public SearchPage search(SearchFlightsQuery query) {
        Objects.requireNonNull(query, "query");
        SearchCriteria criteria = toCriteria(query);
        String filterHash = FilterHash.of(criteria);
        if (query.cursor() != null) {
            SearchCursor cursor = cursorCodec.decode(query.cursor(), criteria.sort(), filterHash);
            criteria = criteria.withCursor(cursor);
        }
        String cacheKey = SearchCacheKeys.of(criteria, filterHash, query.cursor());

        Optional<SearchCachePort.Lookup> lookup = cacheLookup(cacheKey);
        if (lookup.isPresent() && lookup.get().page().isPresent()) {
            return lookup.get().page().get().asCached();
        }

        List<FlightOffer> rows = repository.search(criteria, clock.instant(), criteria.pageSize() + 1);
        boolean hasNext = rows.size() > criteria.pageSize();
        List<FlightOffer> items = hasNext ? rows.subList(0, criteria.pageSize()) : rows;
        String next = hasNext ? cursorCodec.encode(SearchCursor.after(items.getLast(), criteria.sort()), filterHash) : null;

        SearchPage page = new SearchPage(items, next, false);
        // put under the version read before the database: if ingestion evicted the route meanwhile, the page is dropped
        lookup.ifPresent(l -> cachePut(cacheKey, page, l.version()));
        return page;
    }

    /** Returns the offer unless its first leg has departed: search excludes departed offers the same way. */
    @Override
    public Optional<FlightOffer> get(FlightOfferId id) {
        Instant now = clock.instant();
        return repository.findById(Objects.requireNonNull(id, "id"))
                .filter(o -> o.itinerary().legs().getFirst().departure().toInstant().isAfter(now));
    }

    private SearchCriteria toCriteria(SearchFlightsQuery q) {
        Map<String, String> errors = new LinkedHashMap<>();
        AirportCode origin = parse(q.origin(), AirportCode::new, "origin", "must be a 3-letter IATA airport code", errors);
        AirportCode destination = parse(q.destination(), AirportCode::new, "destination",
                "must be a 3-letter IATA airport code", errors);
        if (origin != null && !airports.isSupported(origin)) {
            errors.put("origin", AirportCatalog.UNSUPPORTED);
        }
        if (destination != null && !airports.isSupported(destination)) {
            errors.put("destination", AirportCatalog.UNSUPPORTED);
        }
        AirlineCode carrier = parse(q.carrier(), AirlineCode::new, "carrier", "must be a 2-character IATA airline code", errors);
        if (carrier != null && !carriers.isSupported(carrier)) {
            errors.put("carrier", CarrierCatalog.UNSUPPORTED);
        }
        SortOrder sort = q.sort() == null ? SortOrder.PRICE_ASC
                : parse(q.sort(), s -> SortOrder.valueOf(s.strip().toUpperCase(Locale.ROOT)), "sort",
                "must be one of PRICE_ASC, PRICE_DESC", errors);
        int pageSize = q.pageSize() == null ? SearchCriteria.DEFAULT_PAGE_SIZE : q.pageSize();
        if (pageSize < 1 || pageSize > SearchCriteria.MAX_PAGE_SIZE) {
            errors.put("pageSize", "must be between 1 and " + SearchCriteria.MAX_PAGE_SIZE);
        }
        if (origin != null && origin.equals(destination) && !errors.containsKey("destination")) {
            errors.put("destination", "must differ from origin");
        }
        Money maxPrice = null;
        if (q.currency() != null) {
            Currency currency = parse(q.currency(), c -> Currency.getInstance(c.strip().toUpperCase(Locale.ROOT)),
                    "currency", "must be an ISO-4217 code", errors);
            if (currency != null && !currency.equals(sellingCurrency)) {
                errors.put("currency", "prices are quoted in " + sellingCurrency + " only");
            } else if (currency != null && q.maxPrice() == null) {
                // currency only states the unit of maxPrice (ADR-0008); alone it would filter nothing
                errors.put("currency", "only allowed with maxPrice");
            }
        }
        if (q.maxPrice() != null) {
            if (q.maxPrice().signum() <= 0) {
                errors.put("maxPrice", "must be positive");
            } else if (q.maxPrice().compareTo(MAX_PRICE) > 0) {
                // Bounds the value before it reaches the filter hash, the cache key and PostgreSQL numeric.
                errors.put("maxPrice", "must not exceed " + MAX_PRICE.toPlainString());
            } else if (q.maxPrice().stripTrailingZeros().scale() > sellingCurrency.getDefaultFractionDigits()) {
                errors.put("maxPrice", "must have at most " + sellingCurrency.getDefaultFractionDigits() + " decimals");
            } else {
                maxPrice = new Money(q.maxPrice(), sellingCurrency);
            }
        }
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
        return new SearchCriteria(origin, destination, q.departureDate(), maxPrice, carrier, sort, pageSize, null);
    }

    private static <T> T parse(String raw, Function<String, T> parser, String field, String message,
                               Map<String, String> errors) {
        if (raw == null) {
            return null;
        }
        try {
            return parser.apply(raw);
        } catch (IllegalArgumentException e) {
            errors.put(field, message);
            return null;
        }
    }

    /** Empty when the cache is unavailable: the search is served from the database and not cached. */
    private Optional<SearchCachePort.Lookup> cacheLookup(String key) {
        try {
            return Optional.of(cache.lookup(key));
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "search cache unavailable, serving from the database", e);
            return Optional.empty();
        }
    }

    private void cachePut(String key, SearchPage page, long version) {
        try {
            cache.put(key, page, cacheTtl, version);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "search cache unavailable, result not cached", e);
        }
    }
}
