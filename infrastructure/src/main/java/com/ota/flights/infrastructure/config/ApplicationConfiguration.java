package com.ota.flights.infrastructure.config;

import com.ota.flights.application.aggregation.AggregateFlightsService;
import com.ota.flights.application.airport.AirportCatalog;
import com.ota.flights.application.carrier.CarrierCatalog;
import com.ota.flights.application.aggregation.ProviderFanOut;
import com.ota.flights.application.cursor.CursorCodec;
import com.ota.flights.application.ingestion.IdempotencySettings;
import com.ota.flights.application.ingestion.IngestFlightsService;
import com.ota.flights.application.ingestion.MaintenanceService;
import com.ota.flights.application.ingestion.MaintenanceSettings;
import com.ota.flights.application.ingestion.QuoteFreshness;
import com.ota.flights.application.port.out.AggregationJobNotifier;
import com.ota.flights.application.port.out.AggregationJobRepository;
import com.ota.flights.application.port.out.FlightOfferRepository;
import com.ota.flights.application.port.out.FlightProviderPort;
import com.ota.flights.application.port.out.IdempotencyGuard;
import com.ota.flights.application.port.out.OfferChangeNotifier;
import com.ota.flights.application.port.out.ProcessedEventRepository;
import com.ota.flights.application.port.out.ProviderOfferRepository;
import com.ota.flights.application.port.out.ProviderSnapshotRepository;
import com.ota.flights.application.port.out.RatesVersionStore;
import com.ota.flights.application.port.out.RawOfferPublisher;
import com.ota.flights.application.port.out.SearchCachePort;
import com.ota.flights.application.port.out.UnitOfWork;
import com.ota.flights.application.search.SearchFlightsService;
import com.ota.flights.domain.aggregation.FlightAggregationService;
import com.ota.flights.domain.pricing.ExchangeRates;
import com.ota.flights.domain.pricing.FixedExchangeRates;
import com.ota.flights.domain.pricing.PricingPolicy;
import com.ota.flights.domain.validation.ValidationPolicy;
import com.ota.flights.infrastructure.cache.RedisIdempotencyGuard;
import com.ota.flights.infrastructure.cache.RedisSearchCache;
import com.ota.flights.infrastructure.events.ApplicationEventJobNotifier;
import com.ota.flights.infrastructure.messaging.OutboxRelay;
import com.ota.flights.infrastructure.provider.ProviderClients;
import com.ota.flights.infrastructure.observability.FlightsMetrics;
import com.ota.flights.infrastructure.observability.LogContext;
import com.ota.flights.infrastructure.observability.MeteredIngestFlightsUseCase;
import com.ota.flights.infrastructure.observability.MeteredSearchCache;
import com.ota.flights.application.port.in.IngestFlightsUseCase;
import com.ota.flights.infrastructure.provider.ProviderProperties;
import com.ota.flights.infrastructure.scheduling.MaintenanceRunner;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.reactive.function.client.WebClient;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Composition root of the use cases (ADR-0001): the application layer stays free of Spring. */
@Configuration(proxyBeanMethods = false)
public class ApplicationConfiguration {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    // --- domain -------------------------------------------------------------------------------------------------

    @Bean
    ExchangeRates exchangeRates(FlightsProperties p) {
        return new FixedExchangeRates(p.sellingCurrency(), p.ratesToSelling(), p.ratesVersion());
    }

    @Bean
    FlightAggregationService flightAggregationService(FlightsProperties p, ExchangeRates rates, Clock clock) {
        return FlightAggregationService.create(ValidationPolicy.defaults(),
                new PricingPolicy(p.sellingCurrency(), p.markupRate()), rates, clock);
    }

    // --- adapters not covered by other configurations -----------------------------------------------------------

    @Bean
    SearchCachePort searchCache(StringRedisTemplate redis, FlightsMetrics metrics) {
        return new MeteredSearchCache(new RedisSearchCache(redis), metrics);
    }

    @Bean
    RedisIdempotencyGuard idempotencyGuard(StringRedisTemplate redis) {
        return new RedisIdempotencyGuard(redis);
    }

    @Bean
    ApplicationEventJobNotifier jobNotifier(ApplicationEventPublisher events) {
        return new ApplicationEventJobNotifier(events);
    }

    @Bean
    List<FlightProviderPort> flightProviders(WebClient.Builder builder, ProviderProperties p) {
        return ProviderClients.create(builder, p);
    }

    // --- use cases ----------------------------------------------------------------------------------------------

    /**
     * Returns how long after creation an unfinished job is failed as abandoned (ADR-0005 rev 3, issue 6). The sweeper
     * measures from creation, so the window covers the longest queue wait (every queued job ahead running to the
     * deadline, {@code threads} at a time), the job's own run, and a one-minute margin.
     */
    static Duration abandonedAfter(Duration deadline, int threads, int queue) {
        long rounds = (queue + threads - 1) / threads + 1L;
        return deadline.multipliedBy(rounds).plusSeconds(60);
    }

    @Bean(destroyMethod = "shutdownNow")
    ThreadPoolExecutor aggregationExecutor(FlightsProperties p) {
        // Jobs log with the correlation id of the request that started them.
        var executor = new ThreadPoolExecutor(p.aggregationThreads(), p.aggregationThreads(), 60, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(p.aggregationQueue()), Thread.ofPlatform().name("aggregation-", 0).factory(),
                new ThreadPoolExecutor.AbortPolicy()) {
            @Override
            public void execute(Runnable task) {
                super.execute(LogContext.propagate(task));
            }
        };
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    @Bean
    AggregateFlightsService aggregateFlightsService(List<FlightProviderPort> providers, ProviderProperties pp,
                                                    AggregationJobRepository jobs, RawOfferPublisher publisher,
                                                    AggregationJobNotifier notifier, ThreadPoolExecutor aggregationExecutor,
                                                    Clock clock, AirportCatalog airports) {
        return new AggregateFlightsService(new ProviderFanOut(providers, pp.deadline()), jobs, publisher, notifier,
                aggregationExecutor, clock, UUID::randomUUID, airports);
    }

    @Bean
    IngestFlightsUseCase ingestFlightsService(FlightAggregationService aggregation, ProviderOfferRepository providerOffers,
                                              FlightOfferRepository flightOffers, ProviderSnapshotRepository snapshots,
                                              ProcessedEventRepository processedEvents, IdempotencyGuard guard,
                                              UnitOfWork unitOfWork, SearchCachePort cache, OfferChangeNotifier notifier,
                                              Clock clock, FlightsProperties p, FlightsMetrics metrics) {
        return new MeteredIngestFlightsUseCase(new IngestFlightsService(aggregation, providerOffers, flightOffers,
                snapshots, processedEvents, guard, unitOfWork, cache, notifier, clock, IdempotencySettings.defaults(),
                new QuoteFreshness(p.quoteMaxAge())), metrics);
    }

    @Bean
    MaintenanceService maintenanceService(FlightAggregationService aggregation, ProviderOfferRepository providerOffers,
                                          FlightOfferRepository flightOffers, ProviderSnapshotRepository snapshots,
                                          ProcessedEventRepository processedEvents, AggregationJobRepository jobs,
                                          RatesVersionStore ratesVersions, ExchangeRates rates, UnitOfWork unitOfWork,
                                          SearchCachePort cache, OfferChangeNotifier notifier, Clock clock,
                                          FlightsProperties p, ProviderProperties pp) {
        MaintenanceSettings defaults = MaintenanceSettings.defaults();
        MaintenanceSettings settings = new MaintenanceSettings(defaults.pageSize(), defaults.maxPagesPerRun(),
                abandonedAfter(pp.deadline(), p.aggregationThreads(), p.aggregationQueue()),
                defaults.processedRetention(), defaults.jobRetention());
        return new MaintenanceService(aggregation, providerOffers, flightOffers, snapshots, processedEvents, jobs,
                ratesVersions, rates, unitOfWork, cache, notifier, clock, new QuoteFreshness(p.quoteMaxAge()), settings,
                UUID::randomUUID);
    }

    @Bean
    SearchFlightsService searchFlightsService(FlightOfferRepository flightOffers, SearchCachePort cache, Clock clock,
                                              FlightsProperties p, AirportCatalog airports,
                                              CarrierCatalog carriers) {
        return new SearchFlightsService(flightOffers, cache,
                new CursorCodec(p.cursorSecret().getBytes(StandardCharsets.UTF_8)), p.sellingCurrency(), clock,
                p.searchCacheTtl(), airports, carriers);
    }

    /** Airports accepted as origin or destination ({@code flights.airports}); any other airport is rejected with 400. */
    @Bean
    AirportCatalog airportCatalog(FlightsProperties p) {
        if (p.airports().isEmpty()) {
            // An empty list (or a misspelled key) accepts any airport: say so, since validation is then off.
            java.util.logging.Logger.getLogger(ApplicationConfiguration.class.getName())
                    .warning("flights.airports is empty: any IATA airport code is accepted");
        }
        return AirportCatalog.of(p.airports());
    }

    /** Carriers accepted as the search filter ({@code flights.carriers}); any other carrier is rejected with 400. */
    @Bean
    CarrierCatalog carrierCatalog(FlightsProperties p) {
        if (p.carriers().isEmpty()) {
            java.util.logging.Logger.getLogger(ApplicationConfiguration.class.getName())
                    .warning("flights.carriers is empty: any IATA airline code is accepted");
        }
        return CarrierCatalog.of(p.carriers());
    }

    @Bean
    MaintenanceRunner maintenanceRunner(MaintenanceService maintenance, OutboxRelay outbox, JdbcTemplate jdbc,
                                        Clock clock) {
        return new MaintenanceRunner(maintenance, outbox, jdbc, clock, Duration.ofMinutes(5), Duration.ofDays(1));
    }
}
