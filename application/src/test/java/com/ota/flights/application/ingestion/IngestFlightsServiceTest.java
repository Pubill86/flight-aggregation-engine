package com.ota.flights.application.ingestion;

import com.ota.flights.application.fakes.InMemoryFlightOfferRepository;
import com.ota.flights.application.fakes.InMemoryIdempotency;
import com.ota.flights.application.fakes.InMemoryProviderOfferRepository;
import com.ota.flights.application.fakes.InMemoryProviderSnapshots;
import com.ota.flights.application.fakes.InMemorySearchCache;
import com.ota.flights.application.fakes.Recorders;
import com.ota.flights.application.port.in.IngestResult;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.application.port.out.IdempotencyGuard;
import com.ota.flights.application.port.out.OfferChange;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.ProviderId;
import com.ota.flights.domain.model.ProviderOffer;
import com.ota.flights.domain.validation.ViolationCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.BETA;
import static com.ota.flights.application.Fixtures.CLOCK;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.GAMMA;
import static com.ota.flights.application.Fixtures.T0;
import static com.ota.flights.application.Fixtures.aggregation;
import static com.ota.flights.application.Fixtures.airport;
import static com.ota.flights.application.Fixtures.eur;
import static com.ota.flights.application.Fixtures.leg;
import static com.ota.flights.application.Fixtures.madBcn;
import static com.ota.flights.application.Fixtures.madJfk;
import static com.ota.flights.application.Fixtures.offer;
import static com.ota.flights.application.Fixtures.usd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("IngestFlightsService: idempotent, incremental re-aggregation (ADR-0005, ADR-0007)")
class IngestFlightsServiceTest {

    private static final RouteKey MAD_BCN = new RouteKey(airport("MAD"), airport("BCN"), DAY);

    private InMemoryProviderOfferRepository providerOffers;
    private InMemoryFlightOfferRepository flightOffers;
    private InMemoryIdempotency idempotency;
    private InMemorySearchCache cache;
    private Recorders.Changes changes;
    private Recorders.DirectUnitOfWork unitOfWork;
    private InMemoryProviderSnapshots snapshots;
    private IngestFlightsService service;

    @BeforeEach
    void setUp() {
        providerOffers = new InMemoryProviderOfferRepository();
        flightOffers = new InMemoryFlightOfferRepository();
        idempotency = new InMemoryIdempotency();
        cache = new InMemorySearchCache();
        changes = new Recorders.Changes();
        unitOfWork = new Recorders.DirectUnitOfWork();
        snapshots = new InMemoryProviderSnapshots();
        service = new IngestFlightsService(aggregation(), providerOffers, flightOffers, snapshots, idempotency.processed,
                idempotency.guard, unitOfWork, cache, changes, CLOCK, IdempotencySettings.defaults(), QuoteFreshness.defaults());
    }

    private static OfferBatch batch(ProviderId provider, ProviderOffer... offers) {
        return batchAt(CLOCK.instant(), provider, offers.length == 0 ? MAD_BCN : RouteKey.of(offers[0]), offers);
    }

    private static OfferBatch batchAt(Instant fetchedAt, ProviderId provider, RouteKey route, ProviderOffer... offers) {
        return new OfferBatch(UUID.randomUUID(), null, provider, route, "corr-1", List.of(offers), fetchedAt);
    }

    private FlightOffer onlyFlightOffer() {
        assertThat(flightOffers.rows).hasSize(1);
        return flightOffers.rows.values().iterator().next();
    }

    @Nested
    @DisplayName("aggregation across batches")
    class Aggregation {

        @Test
        @DisplayName("first batch: stores provider offers, publishes the priced offer, evicts the route, records the event")
        void firstBatch() {
            OfferBatch b = batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("100")));

            IngestResult result = service.ingest(b);

            assertThat(result.status()).isEqualTo(IngestResult.Status.PROCESSED);
            assertThat(result.created()).isEqualTo(1);
            assertThat(providerOffers.rows).hasSize(1);
            assertThat(onlyFlightOffer().finalPrice()).isEqualTo(eur("105.00"));
            assertThat(changes.all).singleElement().satisfies(c -> {
                assertThat(c.type()).isEqualTo(OfferChange.Type.CREATED);
                assertThat(c.newPrice()).isEqualTo(eur("105.00"));
                assertThat(c.firstDepartureAt())
                        .isEqualTo(onlyFlightOffer().itinerary().legs().getFirst().departure().toInstant());
            });
            assertThat(cache.evicted).containsExactly(MAD_BCN);
            assertThat(idempotency.processed.ids).containsExactly(b.eventId());
            assertThat(idempotency.guard.keys).containsValue(IdempotencyGuard.Reservation.ALREADY_COMPLETED);
            assertThat(unitOfWork.transactions).isEqualTo(1);
        }

        @Test
        @DisplayName("a cheaper offer from another provider, arriving later, replaces the winner (cross-batch dedup)")
        void cheaperLater() {
            service.ingest(batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("100"))));
            IngestResult result = service.ingest(batch(BETA, offer(BETA, "B1", madBcn(), usd("100")))); // 90 EUR

            assertThat(result.updated()).isEqualTo(1);
            FlightOffer winner = onlyFlightOffer();
            assertThat(winner.selectedOffer().provider()).isEqualTo(BETA);
            assertThat(winner.finalPrice()).isEqualTo(eur("94.50"));
            assertThat(winner.offerCount()).isEqualTo(2);
            assertThat(changes.all.getLast()).satisfies(c -> {
                assertThat(c.type()).isEqualTo(OfferChange.Type.UPDATED);
                assertThat(c.previousPrice()).isEqualTo(eur("105.00"));
                assertThat(c.newPrice()).isEqualTo(eur("94.50"));
            });
        }

        @Test
        @DisplayName("a more expensive offer does not change the price (only the competitor count)")
        void moreExpensiveLater() {
            service.ingest(batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("100"))));
            service.ingest(batch(GAMMA, offer(GAMMA, "G1", madBcn(), eur("150"))));

            FlightOffer winner = onlyFlightOffer();
            assertThat(winner.selectedOffer().provider()).isEqualTo(ALPHA);
            assertThat(winner.finalPrice()).isEqualTo(eur("105.00"));
            assertThat(winner.offerCount()).isEqualTo(2);
            assertThat(changes.all).extracting(OfferChange::type)
                    .containsExactly(OfferChange.Type.CREATED, OfferChange.Type.UPDATED);
        }

        @Test
        @DisplayName("an identical re-quote with a new event id changes nothing: no write, no event, no eviction")
        void unchangedRequote() {
            service.ingest(batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("100"))));
            int upserts = flightOffers.upsertCalls;
            cache.evicted.clear();

            IngestResult result = service.ingest(batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("100"))));

            assertThat(result.created() + result.updated() + result.removed()).isZero();
            assertThat(flightOffers.upsertCalls).isEqualTo(upserts);
            assertThat(changes.all).hasSize(1);
            assertThat(cache.evicted).isEmpty();
        }

        @Test
        @DisplayName("markup is never compounded: 10 re-ingestions still give base x 1.05")
        void markupOnce() {
            for (int i = 0; i < 10; i++) {
                service.ingest(batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("100"))));
            }
            assertThat(onlyFlightOffer().finalPrice()).isEqualTo(eur("105.00"));
        }

        @Test
        @DisplayName("invalid offers are counted but never stored")
        void invalidNotStored() {
            var dead = new com.ota.flights.domain.model.Itinerary(List.of(leg("IB", "9", "MAD", "BCN", T0, Duration.ZERO)));

            IngestResult result = service.ingest(batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("100")),
                    offer(ALPHA, "A2", dead, eur("5"))));

            assertThat(result.stats().rejected()).isEqualTo(1);
            assertThat(result.stats().rejectionsByReason()).containsKey(ViolationCode.NON_POSITIVE_DURATION);
            assertThat(providerOffers.rows).hasSize(1);
            assertThat(flightOffers.rows).hasSize(1);
        }

        @Test
        @DisplayName("a provider re-quoting its offer as invalid withdraws it; the group falls back to the next provider")
        void invalidRequoteWithdraws() {
            service.ingest(batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("80"))));
            service.ingest(batch(BETA, offer(BETA, "B1", madBcn(), eur("100"))));

            service.ingest(batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("0")))); // invalid price

            assertThat(providerOffers.rows).hasSize(1);
            assertThat(onlyFlightOffer().selectedOffer().provider()).isEqualTo(BETA);
        }

        @Test
        @DisplayName("when the last valid offer of a group is withdrawn the aggregated offer is REMOVED")
        void lastOfferWithdrawn() {
            service.ingest(batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("80"))));

            IngestResult result = service.ingest(batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("0"))));

            assertThat(result.removed()).isEqualTo(1);
            assertThat(flightOffers.rows).isEmpty();
            assertThat(changes.all.getLast().type()).isEqualTo(OfferChange.Type.REMOVED);
            assertThat(cache.evicted).contains(MAD_BCN);
        }

        @Test
        @DisplayName("a quote moved to another itinerary leaves its old group and recomputes both")
        void movedQuote() {
            service.ingest(batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("80"))));

            IngestResult result = service.ingest(batch(ALPHA, offer(ALPHA, "A1", madJfk(), eur("300"))));

            assertThat(result.created()).isEqualTo(1);
            assertThat(result.removed()).isEqualTo(1);
            assertThat(onlyFlightOffer().itinerary()).isEqualTo(madJfk());
            assertThat(providerOffers.rows).hasSize(1);
            assertThat(cache.evicted).contains(MAD_BCN, new RouteKey(airport("MAD"), airport("JFK"), DAY));
        }

        @Test
        @DisplayName("concurrency: the affected groups are locked before any group is read")
        void locksBeforeReading() {
            ProviderOffer quote = offer(ALPHA, "A1", madBcn(), eur("100"));
            service.ingest(batch(ALPHA, quote));

            assertThat(providerOffers.calls.indexOf("lock")).isLessThan(providerOffers.calls.indexOf("findByGroupKeys"));
            assertThat(providerOffers.lockCalls).containsExactly(List.of(quote.groupKey()));
        }

        @Test
        @DisplayName("concurrency: a re-quote that moves groups also locks its previous group before reading it")
        void locksPreviousGroup() {
            ProviderOffer before = offer(ALPHA, "A1", madBcn(), eur("80"));
            ProviderOffer after = offer(ALPHA, "A1", madJfk(), eur("300"));
            service.ingest(batch(ALPHA, before));
            providerOffers.calls.clear();
            providerOffers.lockCalls.clear();

            service.ingest(batch(ALPHA, after));

            // both groups in one call: the adapter sorts them, so concurrent callers cannot deadlock
            assertThat(providerOffers.lockCalls).containsExactly(List.of(after.groupKey(), before.groupKey()));
            assertThat(providerOffers.calls.lastIndexOf("lock")).isLessThan(providerOffers.calls.indexOf("findByGroupKeys"));
        }

        @Test
        @DisplayName("an empty batch is processed and recorded (so its redelivery is a duplicate)")
        void emptyBatch() {
            OfferBatch b = batch(ALPHA);
            assertThat(service.ingest(b).status()).isEqualTo(IngestResult.Status.PROCESSED);
            assertThat(service.ingest(b).status()).isEqualTo(IngestResult.Status.DUPLICATE);
        }
    }

    @Nested
    @DisplayName("offer lifecycle: snapshots, withdrawal, versions (ADR-0005 rev 3)")
    class Lifecycle {

        private final Instant t1 = CLOCK.instant().minus(Duration.ofHours(2));
        private final Instant t2 = CLOCK.instant().minus(Duration.ofHours(1));

        @Test
        @DisplayName("a newer snapshot without a quote withdraws it; its group is recomputed and the offer removed")
        void withdrawal() {
            ProviderOffer a1 = offer(ALPHA, "A1", madBcn(), eur("100"));
            ProviderOffer a2 = offer(ALPHA, "A2", madBcn("VY", "1001", 60), eur("70"));
            service.ingest(batchAt(t1, ALPHA, MAD_BCN, a1, a2));
            assertThat(flightOffers.rows).hasSize(2);

            IngestResult result = service.ingest(batchAt(t2, ALPHA, MAD_BCN, a1));

            assertThat(result.withdrawn()).isEqualTo(1);
            assertThat(result.removed()).isEqualTo(1);
            assertThat(providerOffers.rows).containsOnlyKeys(com.ota.flights.application.port.out.ProviderOfferKey.of(a1));
            assertThat(onlyFlightOffer().selectedOffer()).isEqualTo(a1);
            assertThat(changes.all).anyMatch(c -> c.type() == OfferChange.Type.REMOVED);
        }

        @Test
        @DisplayName("withdrawing one provider's quote falls back to another provider's quote in the same group")
        void withdrawalFallsBack() {
            service.ingest(batchAt(t1, ALPHA, MAD_BCN, offer(ALPHA, "A1", madBcn(), eur("80"))));
            service.ingest(batchAt(t1, GAMMA, MAD_BCN, offer(GAMMA, "G1", madBcn(), eur("100"))));

            IngestResult result = service.ingest(batchAt(t2, ALPHA, MAD_BCN)); // Alpha: "no flights" now

            assertThat(result.withdrawn()).isEqualTo(1);
            assertThat(onlyFlightOffer().selectedOffer().provider()).isEqualTo(GAMMA);
            assertThat(onlyFlightOffer().offerCount()).isEqualTo(1);
        }

        @Test
        @DisplayName("withdrawal is scoped to the batch's provider and route: other providers and routes are kept")
        void withdrawalScope() {
            service.ingest(batchAt(t1, ALPHA, MAD_BCN, offer(ALPHA, "A1", madBcn(), eur("80"))));
            service.ingest(batchAt(t1, ALPHA, RouteKey.of(offer(ALPHA, "A9", madJfk(), eur("1"))),
                    offer(ALPHA, "A9", madJfk(), eur("300"))));
            service.ingest(batchAt(t1, BETA, MAD_BCN, offer(BETA, "B1", madBcn(), usd("100"))));

            service.ingest(batchAt(t2, ALPHA, MAD_BCN));

            assertThat(providerOffers.rows.values()).extracting(o -> o.providerOfferId())
                    .containsExactlyInAnyOrder("A9", "B1");
        }

        @Test
        @DisplayName("the groups of withdrawal candidates are locked before any group is read")
        void withdrawalLocksFirst() {
            ProviderOffer a1 = offer(ALPHA, "A1", madBcn(), eur("80"));
            service.ingest(batchAt(t1, ALPHA, MAD_BCN, a1));
            providerOffers.calls.clear();
            providerOffers.lockCalls.clear();

            service.ingest(batchAt(t2, ALPHA, MAD_BCN));

            assertThat(providerOffers.lockCalls).containsExactly(List.of(a1.groupKey()));
            assertThat(providerOffers.calls.indexOf("lock")).isLessThan(providerOffers.calls.indexOf("withdrawLocked"))
                    .isLessThan(providerOffers.calls.indexOf("findByGroupKeys"));
        }

        @Test
        @DisplayName("an older snapshot (replay or delayed batch) is STALE: nothing is resurrected or changed")
        void olderSnapshotIsStale() {
            ProviderOffer a1 = offer(ALPHA, "A1", madBcn(), eur("80"));
            service.ingest(batchAt(t1, ALPHA, MAD_BCN, a1));
            service.ingest(batchAt(t2, ALPHA, MAD_BCN)); // withdraws A1
            changes.all.clear();

            OfferBatch replay = batchAt(t1, ALPHA, MAD_BCN, a1);
            IngestResult result = service.ingest(replay);

            assertThat(result.status()).isEqualTo(IngestResult.Status.STALE);
            assertThat(providerOffers.rows).isEmpty();
            assertThat(flightOffers.rows).isEmpty();
            assertThat(changes.all).isEmpty();
            assertThat(idempotency.processed.ids).contains(replay.eventId());
            assertThat(service.ingest(replay).status()).isEqualTo(IngestResult.Status.DUPLICATE);
        }

        @Test
        @DisplayName("a batch older than the maximum quote age is STALE")
        void tooOld() {
            OfferBatch old = batchAt(CLOCK.instant().minus(Duration.ofHours(7)), ALPHA, MAD_BCN,
                    offer(ALPHA, "A1", madBcn(), eur("80")));

            assertThat(service.ingest(old).status()).isEqualTo(IngestResult.Status.STALE);
            assertThat(providerOffers.rows).isEmpty();
            assertThat(snapshots.marks).isEmpty();
        }

        @Test
        @DisplayName("snapshots with the same fetch time are both applied")
        void sameInstant() {
            service.ingest(batchAt(t1, ALPHA, MAD_BCN, offer(ALPHA, "A1", madBcn(), eur("80"))));
            IngestResult second = service.ingest(batchAt(t1, ALPHA, MAD_BCN, offer(ALPHA, "A1", madBcn(), eur("75"))));

            assertThat(second.status()).isEqualTo(IngestResult.Status.PROCESSED);
            assertThat(onlyFlightOffer().basePrice()).isEqualTo(eur("75"));
        }

        @Test
        @DisplayName("version guard: a batch quote older than the stored one (moved between routes) is ignored, not written")
        void quoteVersionGuard() {
            ProviderOffer newer = offer(ALPHA, "A1", madJfk(), eur("300"));
            providerOffers.store(newer, t2);
            ProviderOffer older = offer(ALPHA, "A1", madBcn(), eur("10"));

            IngestResult result = service.ingest(batchAt(t1, ALPHA, MAD_BCN, older));

            assertThat(result.status()).isEqualTo(IngestResult.Status.PROCESSED);
            assertThat(result.staleQuotes()).isEqualTo(1);
            assertThat(providerOffers.rows.values()).containsExactly(newer);
            assertThat(providerOffers.fetchedAt.values()).containsExactly(t2);
            assertThat(flightOffers.rows.values()).noneMatch(o -> o.itinerary().equals(madBcn()));
        }

        @Test
        @DisplayName("quotes are stored with the batch's fetch time and offers with the rates version")
        void versionsRecorded() {
            service.ingest(batchAt(t1, ALPHA, MAD_BCN, offer(ALPHA, "A1", madBcn(), eur("80"))));

            assertThat(providerOffers.fetchedAt.values()).containsExactly(t1);
            assertThat(flightOffers.ratesVersions.values()).containsExactly(0L);
        }
    }

    @Nested
    @DisplayName("idempotency under at-least-once delivery")
    class Idempotency {

        @Test
        @DisplayName("redelivery of the same event: DUPLICATE from the fast path, no transaction opened")
        void redelivery() {
            OfferBatch b = batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("100")));
            service.ingest(b);

            IngestResult again = service.ingest(b);

            assertThat(again.status()).isEqualTo(IngestResult.Status.DUPLICATE);
            assertThat(unitOfWork.transactions).isEqualTo(1);
            assertThat(changes.all).hasSize(1);
        }

        @Test
        @DisplayName("Redis lost its keys: the durable processed-event table still detects the duplicate")
        void redisLost() {
            OfferBatch b = batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("100")));
            service.ingest(b);
            idempotency.guard.flush();

            IngestResult again = service.ingest(b);

            assertThat(again.status()).isEqualTo(IngestResult.Status.DUPLICATE);
            assertThat(changes.all).hasSize(1);
            assertThat(idempotency.guard.keys).containsValue(IdempotencyGuard.Reservation.ALREADY_COMPLETED);
        }

        @Test
        @DisplayName("another consumer is processing the same event: IN_PROGRESS, nothing written")
        void concurrentConsumer() {
            OfferBatch b = batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("100")));
            idempotency.guard.tryAcquire(b.eventId().toString(), Duration.ofMinutes(1));

            assertThat(service.ingest(b).status()).isEqualTo(IngestResult.Status.IN_PROGRESS);
            assertThat(providerOffers.rows).isEmpty();
            assertThat(unitOfWork.transactions).isZero();
        }

        @Test
        @DisplayName("a failure mid-transaction releases the reservation and is not marked processed; the retry succeeds")
        void failureThenRetry() {
            OfferBatch b = batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("100")));
            providerOffers.failNextUpsert = new IllegalStateException("connection reset");

            assertThatThrownBy(() -> service.ingest(b)).hasMessageContaining("connection reset");
            assertThat(idempotency.guard.released).containsExactly(b.eventId().toString());
            assertThat(idempotency.processed.ids).isEmpty();
            assertThat(unitOfWork.rolledBack).isEqualTo(1);
            assertThat(cache.evicted).as("eviction happens only after commit").isEmpty();
            assertThat(idempotency.guard.completed).as("reservation is never completed on failure").isEmpty();

            IngestResult retry = service.ingest(b);
            assertThat(retry.status()).isEqualTo(IngestResult.Status.PROCESSED);
            assertThat(onlyFlightOffer().finalPrice()).isEqualTo(eur("105.00"));
        }

        @Test
        @DisplayName("Redis down: ingestion proceeds on the durable check, and a redelivery is still a DUPLICATE")
        void guardDown() {
            idempotency.guard.down = true;
            OfferBatch b = batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("100")));

            assertThat(service.ingest(b).status()).isEqualTo(IngestResult.Status.PROCESSED);
            assertThat(idempotency.processed.ids).containsExactly(b.eventId());
            assertThat(service.ingest(b).status()).isEqualTo(IngestResult.Status.DUPLICATE);
            assertThat(unitOfWork.transactions).isEqualTo(1);
        }

        @Test
        @DisplayName("two consumers both pass the exists check (reservation expired): the second record fails and rolls back")
        void recordRace() {
            OfferBatch b = batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("100")));
            service.ingest(b);
            idempotency.guard.flush();
            idempotency.processed.blindExists = true;
            cache.evicted.clear();

            assertThatThrownBy(() -> service.ingest(b)).hasMessageContaining("duplicate key");
            assertThat(unitOfWork.rolledBack).isEqualTo(1);
            assertThat(idempotency.guard.released).containsExactly(b.eventId().toString());
            assertThat(cache.evicted).isEmpty();
            assertThat(changes.all).hasSize(1); // only the first, committed ingestion's CREATED
        }

        @Test
        @DisplayName("a cache outage after commit does not fail an already committed ingestion")
        void cacheDownAfterCommit() {
            cache.down = true;
            IngestResult result = service.ingest(batch(ALPHA, offer(ALPHA, "A1", madBcn(), eur("100"))));
            assertThat(result.status()).isEqualTo(IngestResult.Status.PROCESSED);
            assertThat(flightOffers.rows).hasSize(1);
        }
    }

    @Test
    @DisplayName("idempotency settings must be positive and the completed TTL at least the reservation TTL")
    void settings() {
        assertThatThrownBy(() -> new IdempotencySettings(Duration.ZERO, Duration.ofHours(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IdempotencySettings(Duration.ofHours(2), Duration.ofHours(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
