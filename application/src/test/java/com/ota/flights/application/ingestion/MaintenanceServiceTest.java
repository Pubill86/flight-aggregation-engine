package com.ota.flights.application.ingestion;

import com.ota.flights.application.fakes.InMemoryFlightOfferRepository;
import com.ota.flights.application.fakes.InMemoryIdempotency;
import com.ota.flights.application.fakes.InMemoryProviderOfferRepository;
import com.ota.flights.application.fakes.InMemoryProviderSnapshots;
import com.ota.flights.application.fakes.InMemoryRatesVersions;
import com.ota.flights.application.fakes.InMemorySearchCache;
import com.ota.flights.application.fakes.Recorders;
import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.job.JobStatus;
import com.ota.flights.application.job.ProviderOutcome;
import com.ota.flights.application.port.in.AggregationRequest;
import com.ota.flights.application.port.in.MaintenanceResult;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.application.port.out.OfferChange;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.aggregation.FlightAggregationService;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.ProviderId;
import com.ota.flights.domain.model.ProviderOffer;
import com.ota.flights.domain.pricing.ExchangeRates;
import com.ota.flights.domain.pricing.FixedExchangeRates;
import com.ota.flights.domain.pricing.PricingPolicy;
import com.ota.flights.domain.validation.ValidationPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.BETA;
import static com.ota.flights.application.Fixtures.CLOCK;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.EUR;
import static com.ota.flights.application.Fixtures.GAMMA;
import static com.ota.flights.application.Fixtures.RATES;
import static com.ota.flights.application.Fixtures.USD;
import static com.ota.flights.application.Fixtures.airport;
import static com.ota.flights.application.Fixtures.eur;
import static com.ota.flights.application.Fixtures.madBcn;
import static com.ota.flights.application.Fixtures.offer;
import static com.ota.flights.application.Fixtures.usd;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("MaintenanceService: expiry, departed purge, re-pricing, abandoned jobs, housekeeping (ADR-0005 rev 3)")
class MaintenanceServiceTest {

    private static final RouteKey MAD_BCN = new RouteKey(airport("MAD"), airport("BCN"), DAY);

    private InMemoryProviderOfferRepository providerOffers;
    private InMemoryFlightOfferRepository flightOffers;
    private InMemoryProviderSnapshots snapshots;
    private InMemoryIdempotency idempotency;
    private InMemorySearchCache cache;
    private Recorders.Changes changes;
    private Recorders.Jobs jobs;
    private InMemoryRatesVersions ratesVersions;
    private IngestFlightsService ingest;

    @BeforeEach
    void setUp() {
        providerOffers = new InMemoryProviderOfferRepository();
        flightOffers = new InMemoryFlightOfferRepository();
        snapshots = new InMemoryProviderSnapshots();
        idempotency = new InMemoryIdempotency();
        cache = new InMemorySearchCache();
        changes = new Recorders.Changes();
        jobs = new Recorders.Jobs();
        ratesVersions = new InMemoryRatesVersions();
        ingest = new IngestFlightsService(aggregationWith(RATES, CLOCK), providerOffers, flightOffers, snapshots,
                idempotency.processed, idempotency.guard, new Recorders.DirectUnitOfWork(), cache, changes, CLOCK,
                IdempotencySettings.defaults(), QuoteFreshness.defaults());
    }

    private static FlightAggregationService aggregationWith(ExchangeRates rates, Clock clock) {
        return FlightAggregationService.create(ValidationPolicy.defaults(), PricingPolicy.defaults(EUR), rates, clock);
    }

    private MaintenanceService maintenance(ExchangeRates rates, Clock clock) {
        return new MaintenanceService(aggregationWith(rates, clock), providerOffers, flightOffers, snapshots,
                idempotency.processed, jobs, ratesVersions, rates, new Recorders.DirectUnitOfWork(), cache, changes,
                clock, QuoteFreshness.defaults(), new MaintenanceSettings(2, 10, Duration.ofSeconds(72),
                        Duration.ofDays(15), Duration.ofDays(7)), UUID::randomUUID);
    }

    private void ingestAt(Instant fetchedAt, ProviderId provider, ProviderOffer... offers) {
        ingest.ingest(new OfferBatch(UUID.randomUUID(), null, provider, MAD_BCN, "c", List.of(offers), fetchedAt));
    }

    private static Clock at(Instant instant) {
        return Clock.fixed(instant, ZoneOffset.UTC);
    }

    private FlightOffer onlyFlightOffer() {
        assertThat(flightOffers.rows).hasSize(1);
        return flightOffers.rows.values().iterator().next();
    }

    @Nested
    @DisplayName("expireStaleQuotes")
    class Expiry {

        @Test
        @DisplayName("quotes older than the maximum age are deleted and their group falls back to a fresher quote")
        void expires() {
            ingestAt(CLOCK.instant().minus(Duration.ofHours(5)), ALPHA, offer(ALPHA, "A1", madBcn(), eur("80")));
            ingestAt(CLOCK.instant(), GAMMA, offer(GAMMA, "G1", madBcn(), eur("100")));
            changes.all.clear();
            cache.evicted.clear();

            MaintenanceResult result = maintenance(RATES, at(CLOCK.instant().plus(Duration.ofHours(2)))).expireStaleQuotes();

            assertThat(result.affected()).isEqualTo(1);
            assertThat(onlyFlightOffer().selectedOffer().provider()).isEqualTo(GAMMA);
            assertThat(changes.all).singleElement().satisfies(c -> assertThat(c.type()).isEqualTo(OfferChange.Type.UPDATED));
            assertThat(cache.evicted).contains(MAD_BCN);
        }

        @Test
        @DisplayName("the expired quote's group is locked before it is read, and the delete is lock-scoped")
        void locksFirst() {
            ProviderOffer a1 = offer(ALPHA, "A1", madBcn(), eur("80"));
            ingestAt(CLOCK.instant().minus(Duration.ofHours(5)), ALPHA, a1);
            providerOffers.calls.clear();
            providerOffers.lockCalls.clear();

            maintenance(RATES, at(CLOCK.instant().plus(Duration.ofHours(2)))).expireStaleQuotes();

            assertThat(providerOffers.lockCalls).containsExactly(List.of(a1.groupKey()));
            assertThat(providerOffers.calls.indexOf("lock")).isLessThan(providerOffers.calls.indexOf("expireLocked"));
            assertThat(flightOffers.rows).isEmpty();
        }

        @Test
        @DisplayName("fresh quotes are kept; nothing to do is a no-op")
        void fresh() {
            ingestAt(CLOCK.instant(), ALPHA, offer(ALPHA, "A1", madBcn(), eur("80")));

            MaintenanceResult result = maintenance(RATES, CLOCK).expireStaleQuotes();

            assertThat(result.affected()).isZero();
            assertThat(result.pages()).isZero();
            assertThat(flightOffers.rows).hasSize(1);
        }

        @Test
        @DisplayName("works through several pages")
        void paged() {
            Instant old = CLOCK.instant().minus(Duration.ofHours(5));
            ingestAt(old, ALPHA, offer(ALPHA, "A1", madBcn(), eur("80")), offer(ALPHA, "A2", madBcn("VY", "1", 30), eur("81")),
                    offer(ALPHA, "A3", madBcn("VY", "2", 60), eur("82")));

            MaintenanceResult result = maintenance(RATES, at(CLOCK.instant().plus(Duration.ofHours(2)))).expireStaleQuotes();

            assertThat(result.affected()).isEqualTo(3);
            assertThat(result.pages()).isEqualTo(2);
            assertThat(providerOffers.rows).isEmpty();
            assertThat(flightOffers.rows).isEmpty();
        }
    }

    @Nested
    @DisplayName("purgeDeparted")
    class Departed {

        @Test
        @DisplayName("departed groups are deleted from both tables without change events; old snapshot marks too")
        void purges() {
            ingestAt(CLOCK.instant(), ALPHA, offer(ALPHA, "A1", madBcn(), eur("80")));
            changes.all.clear();

            MaintenanceResult result = maintenance(RATES, at(Instant.parse("2027-01-17T00:00:00Z"))).purgeDeparted();

            assertThat(result.affected()).isEqualTo(2); // one group + one snapshot mark
            assertThat(providerOffers.rows).isEmpty();
            assertThat(flightOffers.rows).isEmpty();
            assertThat(snapshots.marks).isEmpty();
            assertThat(changes.all).isEmpty();
        }

        @Test
        @DisplayName("future flights are kept")
        void keepsFuture() {
            ingestAt(CLOCK.instant(), ALPHA, offer(ALPHA, "A1", madBcn(), eur("80")));

            assertThat(maintenance(RATES, CLOCK).purgeDeparted().affected()).isZero();
            assertThat(flightOffers.rows).hasSize(1);
            assertThat(snapshots.marks).hasSize(1);
        }
    }

    @Nested
    @DisplayName("repriceOutdatedGroups")
    class Repricing {

        private final ExchangeRates v2 = new FixedExchangeRates(EUR, Map.of(USD, new BigDecimal("0.80")), 2);

        @Test
        @DisplayName("a new rates version re-prices foreign-currency offers and stamps every offer, then is a no-op")
        void reprices() {
            ingestAt(CLOCK.instant(), BETA, offer(BETA, "B1", madBcn(), usd("100")));                 // 90 EUR -> 94.50
            ingestAt(CLOCK.instant(), ALPHA, offer(ALPHA, "A2", madBcn("VY", "1", 30), eur("50")));  // EUR only
            changes.all.clear();

            MaintenanceResult result = maintenance(v2, CLOCK).repriceOutdatedGroups();

            assertThat(result.affected()).isEqualTo(2);
            assertThat(result.changes()).isEqualTo(1); // only the USD offer changed price
            assertThat(flightOffers.rows.values()).filteredOn(o -> o.selectedOffer().provider().equals(BETA))
                    .singleElement().satisfies(o -> assertThat(o.finalPrice()).isEqualTo(eur("84.00")));
            assertThat(flightOffers.ratesVersions.values()).containsOnly(2L);
            assertThat(ratesVersions.highest).isEqualTo(2);

            assertThat(maintenance(v2, CLOCK).repriceOutdatedGroups().affected()).isZero();
        }

        @Test
        @DisplayName("an instance with older rates than the applied version does not re-price backwards")
        void olderInstanceSkips() {
            ingestAt(CLOCK.instant(), BETA, offer(BETA, "B1", madBcn(), usd("100")));
            ratesVersions.highest = 3;

            MaintenanceResult result = maintenance(v2, CLOCK).repriceOutdatedGroups();

            assertThat(result.skipped()).isTrue();
            assertThat(onlyFlightOffer().finalPrice()).isEqualTo(eur("94.50"));
        }
    }

    @Nested
    @DisplayName("failAbandonedJobs")
    class Abandoned {

        private final AggregationRequest request = new AggregationRequest(airport("MAD"), airport("BCN"), DAY);

        @Test
        @DisplayName("an old unfinished job is failed; a recent one is kept; the executor's late final write is ignored")
        void sweeps() {
            AggregationJob old = AggregationJob.pending(UUID.randomUUID(), request, CLOCK.instant()).running();
            AggregationJob recent = AggregationJob.pending(UUID.randomUUID(), request, CLOCK.instant().plusSeconds(100));
            jobs.save(old);
            jobs.save(recent);

            MaintenanceResult result = maintenance(RATES, at(CLOCK.instant().plusSeconds(120))).failAbandonedJobs();

            assertThat(result.affected()).isEqualTo(1);
            assertThat(jobs.saved.get(old.id()).status()).isEqualTo(JobStatus.FAILED);
            assertThat(jobs.saved.get(old.id()).failureReason()).startsWith("abandoned");
            assertThat(jobs.saved.get(recent.id()).status()).isEqualTo(JobStatus.PENDING);
            assertThat(jobs.saveIfUnfinished(old.finish(List.of(ProviderOutcome.succeeded(ALPHA, 1, 0, Duration.ZERO)),
                    CLOCK.instant()))).isFalse();
            assertThat(jobs.saved.get(old.id()).status()).isEqualTo(JobStatus.FAILED);
        }
    }

    @Test
    @DisplayName("housekeeping deletes processed events and finished jobs past retention, keeps recent ones")
    void housekeeping() {
        UUID oldEvent = UUID.randomUUID();
        UUID newEvent = UUID.randomUUID();
        idempotency.processed.record(oldEvent, CLOCK.instant());
        idempotency.processed.record(newEvent, CLOCK.instant().plus(Duration.ofDays(10)));
        AggregationJob finished = AggregationJob.pending(UUID.randomUUID(),
                new AggregationRequest(airport("MAD"), airport("BCN"), DAY), CLOCK.instant()).running()
                .fail("x", CLOCK.instant());
        jobs.save(finished);

        MaintenanceResult result = maintenance(RATES, at(CLOCK.instant().plus(Duration.ofDays(16)))).purgeHousekeeping();

        assertThat(result.affected()).isEqualTo(2);
        assertThat(idempotency.processed.ids).containsExactly(newEvent);
        assertThat(jobs.saved).isEmpty();
    }

    @Test
    @DisplayName("settings reject non-positive values")
    void settings() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new MaintenanceSettings(0, 1, Duration.ofSeconds(1),
                Duration.ofDays(1), Duration.ofDays(1))).isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new QuoteFreshness(Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(MaintenanceSettings.defaults().pageSize()).isEqualTo(100);
    }
}
