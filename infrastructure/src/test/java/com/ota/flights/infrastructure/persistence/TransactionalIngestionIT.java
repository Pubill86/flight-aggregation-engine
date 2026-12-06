package com.ota.flights.infrastructure.persistence;

import com.ota.flights.application.ingestion.IdempotencySettings;
import com.ota.flights.application.ingestion.IngestFlightsService;
import com.ota.flights.application.ingestion.QuoteFreshness;
import com.ota.flights.application.port.in.IngestResult;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.application.port.in.SearchPage;
import com.ota.flights.application.port.out.IdempotencyGuard;
import com.ota.flights.application.port.out.ProviderOfferKey;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.application.port.out.SearchCachePort;
import com.ota.flights.application.port.out.UnitOfWork;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.ProviderId;
import com.ota.flights.domain.model.ProviderOffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.BETA;
import static com.ota.flights.application.Fixtures.CLOCK;
import static com.ota.flights.application.Fixtures.aggregation;
import static com.ota.flights.application.Fixtures.eur;
import static com.ota.flights.application.Fixtures.madBcn;
import static com.ota.flights.application.Fixtures.offer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Phase 3 entry criterion 2 (design review): real rollback, real concurrency at READ COMMITTED, and a durable
 * duplicate check, against PostgreSQL (Testcontainers; needs Docker).
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("Transactional ingestion on PostgreSQL")
class TransactionalIngestionIT {

    private final UnitOfWork unitOfWork = PostgresSupport.unitOfWork(Duration.ofSeconds(5));
    private final JdbcProviderOfferRepository providerOffers =
            new JdbcProviderOfferRepository(PostgresSupport.client(), PostgresSupport.template());
    private final JdbcFlightOfferRepository flightOffers =
            new JdbcFlightOfferRepository(PostgresSupport.client(), PostgresSupport.template());
    private final JdbcProcessedEventRepository processedEvents = new JdbcProcessedEventRepository(PostgresSupport.client());
    private final JdbcProviderSnapshotRepository snapshots = new JdbcProviderSnapshotRepository(PostgresSupport.client());

    private final IngestFlightsService ingest = new IngestFlightsService(aggregation(), providerOffers, flightOffers,
            snapshots, processedEvents, ALWAYS_ACQUIRE, unitOfWork, NO_CACHE, (eventId, changes) -> { },
            CLOCK, IdempotencySettings.defaults(), QuoteFreshness.defaults());

    private final ProviderOffer alpha = offer(ALPHA, "A1", madBcn(), eur("80.50"));
    private final ProviderOffer beta = offer(BETA, "B1", madBcn(), eur("75"));

    @BeforeEach
    void cleanDatabase() {
        PostgresSupport.reset();
    }

    @Nested
    @DisplayName("UnitOfWork")
    class Rollback {

        @Test
        @DisplayName("an exception rolls back every write of the unit, across tables")
        void rollsBackEveryWrite() {
            UUID eventId = UUID.randomUUID();
            assertThatThrownBy(() -> unitOfWork.inTransaction(() -> {
                providerOffers.upsertAll(List.of(alpha), CLOCK.instant());
                snapshots.advance(ALPHA, RouteKey.of(alpha), CLOCK.instant());
                processedEvents.record(eventId, CLOCK.instant());
                throw new IllegalStateException("boom");
            })).hasMessage("boom");

            assertThat(providerOffers.findByKeys(List.of(ProviderOfferKey.of(alpha)))).isEmpty();
            assertThat(processedEvents.exists(eventId)).isFalse();
            assertThat(snapshots.advance(ALPHA, RouteKey.of(alpha), CLOCK.instant().minusSeconds(1)))
                    .as("no mark was left behind").isTrue();
        }

        @Test
        @DisplayName("a successful unit commits; its result is returned")
        void commits() {
            String result = unitOfWork.inTransaction(() -> {
                providerOffers.upsertAll(List.of(alpha), CLOCK.instant());
                return "done";
            });

            assertThat(result).isEqualTo("done");
            assertThat(providerOffers.findByKeys(List.of(ProviderOfferKey.of(alpha)))).containsExactly(alpha);
        }

        @Test
        @DisplayName("runs at READ COMMITTED with the configured lock timeout")
        void isolationAndLockTimeout() {
            var settings = unitOfWork.inTransaction(() -> PostgresSupport.template().queryForMap(
                    "SELECT current_setting('transaction_isolation') AS iso, current_setting('lock_timeout') AS lt"));

            assertThat(settings).containsEntry("iso", "read committed").containsEntry("lt", "5s");
        }

        @Test
        @DisplayName("a group lock held by another transaction times out and rolls back the waiter")
        void lockTimeout() throws Exception {
            UnitOfWork impatient = PostgresSupport.unitOfWork(Duration.ofMillis(300));
            CountDownLatch locked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                var holder = CompletableFuture.runAsync(() -> unitOfWork.inTransaction(() -> {
                    providerOffers.lockGroups(List.of(alpha.groupKey()));
                    locked.countDown();
                    await(release);
                    return null;
                }), pool);
                assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

                assertThatThrownBy(() -> impatient.inTransaction(() -> {
                    providerOffers.upsertAll(List.of(beta), CLOCK.instant());
                    providerOffers.lockGroups(List.of(alpha.groupKey()));
                    return null;
                })).isInstanceOf(DataAccessException.class);

                release.countDown();
                holder.get(10, TimeUnit.SECONDS);
                assertThat(providerOffers.findByKeys(List.of(ProviderOfferKey.of(beta)))).as("rolled back").isEmpty();
            } finally {
                release.countDown();
                pool.shutdownNow();
            }
        }
    }

    @Nested
    @DisplayName("Concurrent ingestion (ADR-0007 lock contract)")
    class Concurrency {

        @RepeatedTest(10)
        @DisplayName("an Alpha and a Beta batch for the same group, ingested at once, end with the cheaper winner and offerCount 2")
        void sameGroupConcurrently() throws Exception {
            Instant fetchedAt = CLOCK.instant();
            OfferBatch alphaBatch = batch(ALPHA, alpha, fetchedAt);
            OfferBatch betaBatch = batch(BETA, beta, fetchedAt);
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                var first = CompletableFuture.supplyAsync(() -> { await(start); return ingest.ingest(alphaBatch); }, pool);
                var second = CompletableFuture.supplyAsync(() -> { await(start); return ingest.ingest(betaBatch); }, pool);
                start.countDown();

                assertThat(List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS)))
                        .extracting(IngestResult::status).containsOnly(IngestResult.Status.PROCESSED);
            } finally {
                pool.shutdownNow();
            }

            FlightOffer stored = flightOffers.findById(alpha.groupKey().offerId()).orElseThrow();
            assertThat(stored.selectedOffer()).isEqualTo(beta);
            assertThat(stored.offerCount()).isEqualTo(2);
            assertThat(providerOffers.findByGroupKeys(List.of(alpha.groupKey()))).containsExactlyInAnyOrder(alpha, beta);
        }
    }

    @Nested
    @DisplayName("Durable idempotency")
    class Duplicates {

        @Test
        @DisplayName("record fails on a duplicate event id")
        void recordRejectsDuplicate() {
            UUID eventId = UUID.randomUUID();
            processedEvents.record(eventId, CLOCK.instant());

            assertThatThrownBy(() -> processedEvents.record(eventId, CLOCK.instant()))
                    .isInstanceOf(DuplicateKeyException.class);
        }

        @Test
        @DisplayName("a redelivered batch is a duplicate and changes nothing")
        void redelivery() {
            OfferBatch batch = batch(ALPHA, alpha, CLOCK.instant());
            ingest.ingest(batch);

            assertThat(ingest.ingest(batch).status()).isEqualTo(IngestResult.Status.DUPLICATE);
            assertThat(flightOffers.findById(alpha.groupKey().offerId()).orElseThrow().offerCount()).isEqualTo(1);
        }
    }

    private static OfferBatch batch(ProviderId provider, ProviderOffer offer, Instant fetchedAt) {
        UUID jobId = UUID.randomUUID();
        return new OfferBatch(UUID.randomUUID(), jobId, provider, RouteKey.of(offer), jobId.toString(), List.of(offer),
                fetchedAt);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Thread-safe stand-ins: these tests exercise PostgreSQL, not Redis. */
    private static final IdempotencyGuard ALWAYS_ACQUIRE = new IdempotencyGuard() {
        @Override
        public Reservation tryAcquire(String key, Duration ttl) {
            return Reservation.ACQUIRED;
        }

        @Override
        public void complete(String key, Duration ttl) {
        }

        @Override
        public void release(String key) {
        }
    };

    private static final SearchCachePort NO_CACHE = new SearchCachePort() {
        @Override
        public Lookup lookup(String key) {
            return new Lookup(Optional.empty(), 0);
        }

        @Override
        public void put(String key, SearchPage page, Duration ttl, long version) {
        }

        @Override
        public void evictRoutes(Collection<RouteKey> routes) {
        }
    };
}
