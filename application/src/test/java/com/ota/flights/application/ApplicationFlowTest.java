package com.ota.flights.application;

import com.ota.flights.application.aggregation.AggregateFlightsService;
import com.ota.flights.application.aggregation.ProviderFanOut;
import com.ota.flights.application.cursor.CursorCodec;
import com.ota.flights.application.fakes.FakeProvider;
import com.ota.flights.application.fakes.ManualTime;
import com.ota.flights.application.fakes.InMemoryFlightOfferRepository;
import com.ota.flights.application.fakes.InMemoryIdempotency;
import com.ota.flights.application.fakes.InMemoryProviderOfferRepository;
import com.ota.flights.application.fakes.InMemorySearchCache;
import com.ota.flights.application.fakes.Recorders;
import com.ota.flights.application.ingestion.IdempotencySettings;
import com.ota.flights.application.ingestion.QuoteFreshness;
import com.ota.flights.application.fakes.InMemoryProviderSnapshots;
import com.ota.flights.application.ingestion.IngestFlightsService;
import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.job.JobStatus;
import com.ota.flights.application.port.in.AggregationRequest;
import com.ota.flights.application.port.in.IngestResult;
import com.ota.flights.application.port.in.SearchFlightsQuery;
import com.ota.flights.application.port.in.SearchPage;
import com.ota.flights.application.search.SearchFlightsService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.BETA;
import static com.ota.flights.application.Fixtures.CLOCK;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.EUR;
import static com.ota.flights.application.Fixtures.GAMMA;
import static com.ota.flights.application.Fixtures.SECRET;
import static com.ota.flights.application.Fixtures.aggregation;
import static com.ota.flights.application.Fixtures.airport;
import static com.ota.flights.application.Fixtures.eur;
import static com.ota.flights.application.Fixtures.madBcn;
import static com.ota.flights.application.Fixtures.offer;
import static com.ota.flights.application.Fixtures.usd;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Integration of the three use cases through their ports, wired in-process (the Kafka-less profile):
 * aggregate -> publish -> ingest -> search. Exercises the brief end to end without containers.
 */
@DisplayName("Application flow: aggregate, ingest and search the brief's scenario")
class ApplicationFlowTest {

    @Test
    @DisplayName("3 providers (one down) -> PARTIAL job -> deduplicated cheapest offers, marked up 5%, searchable; replay is a no-op")
    void endToEnd() {
        var providerOffers = new InMemoryProviderOfferRepository();
        var flightOffers = new InMemoryFlightOfferRepository();
        var idempotency = new InMemoryIdempotency();
        var cache = new InMemorySearchCache();
        var changes = new Recorders.Changes();
        var ingest = new IngestFlightsService(aggregation(), providerOffers, flightOffers, new InMemoryProviderSnapshots(),
                idempotency.processed, idempotency.guard, new Recorders.DirectUnitOfWork(), cache, changes, CLOCK,
                IdempotencySettings.defaults(), QuoteFreshness.defaults());

        var publisher = new Recorders.Publisher();
        publisher.downstream = batch -> assertThat(ingest.ingest(batch).status()).isEqualTo(IngestResult.Status.PROCESSED);
        var jobs = new Recorders.Jobs();
        var aggregate = new AggregateFlightsService(new ProviderFanOut(List.of(
                FakeProvider.answering(ALPHA, List.of(
                        offer(ALPHA, "A1", madBcn(), eur("120")),
                        offer(ALPHA, "A2", madBcn("VY", "1001", 60), eur("70")))),
                FakeProvider.answering(BETA, List.of(
                        offer(BETA, "B1", madBcn(), usd("100")))),          // 90 EUR: cheapest for IB3001
                FakeProvider.failing(GAMMA, "HTTP 500")),
                Duration.ofMillis(500), new ManualTime(), new ManualTime()), jobs, publisher, jobs, Runnable::run, CLOCK, UUID::randomUUID);
        var search = new SearchFlightsService(flightOffers, cache, new CursorCodec(SECRET), EUR, CLOCK, Duration.ofSeconds(60));

        // warm the cache with a (stale-to-be) empty result: ingestion must evict it
        assertThat(search.search(SearchFlightsQuery.route("MAD", "BCN", DAY)).items()).isEmpty();

        AggregationJob job = aggregate.start(new AggregationRequest(airport("MAD"), airport("BCN"), DAY));
        assertThat(aggregate.status(job.id())).get().extracting(AggregationJob::status).isEqualTo(JobStatus.PARTIAL);

        SearchPage page = search.search(SearchFlightsQuery.route("MAD", "BCN", DAY));
        assertThat(page.fromCache()).isFalse();
        assertThat(page.items()).hasSize(2);
        assertThat(page.items().get(0).finalPrice()).isEqualTo(eur("73.50"));  // VY 70 * 1.05
        assertThat(page.items().get(1).finalPrice()).isEqualTo(eur("94.50"));  // IB: Beta 100 USD -> 90 EUR * 1.05
        assertThat(page.items().get(1).offerCount()).isEqualTo(2);

        // at-least-once: the broker redelivers every batch
        publisher.batches.forEach(b -> assertThat(ingest.ingest(b).status()).isEqualTo(IngestResult.Status.DUPLICATE));
        assertThat(flightOffers.rows).hasSize(2);
        assertThat(changes.all).hasSize(3); // VY created, IB created by Alpha, IB updated by Beta
    }
}
