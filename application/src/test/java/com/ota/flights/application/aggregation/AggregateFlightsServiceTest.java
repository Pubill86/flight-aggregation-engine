package com.ota.flights.application.aggregation;

import com.ota.flights.application.airport.AirportCatalog;
import com.ota.flights.application.fakes.FakeProvider;
import com.ota.flights.application.fakes.ManualTime;
import com.ota.flights.application.fakes.Recorders;
import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.job.JobStatus;
import com.ota.flights.application.job.ProviderOutcome;
import com.ota.flights.application.port.in.AggregationRequest;
import com.ota.flights.application.port.in.InvalidRequestException;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.application.port.out.FlightProviderPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.BETA;
import static com.ota.flights.application.Fixtures.CLOCK;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.GAMMA;
import static com.ota.flights.application.Fixtures.airport;
import static com.ota.flights.application.Fixtures.eur;
import static com.ota.flights.application.Fixtures.madBcn;
import static com.ota.flights.application.Fixtures.offer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("AggregateFlightsService: asynchronous job with per-provider outcomes")
class AggregateFlightsServiceTest {

    private static final AggregationRequest REQUEST = new AggregationRequest(airport("MAD"), airport("BCN"), DAY);
    private static final Executor DIRECT = Runnable::run;

    private Recorders.Jobs jobs;
    private Recorders.Publisher publisher;
    private final List<Runnable> queued = new ArrayList<>();

    @BeforeEach
    void setUp() {
        jobs = new Recorders.Jobs();
        publisher = new Recorders.Publisher();
    }

    private final ManualTime time = new ManualTime();

    private AggregateFlightsService service(Executor executor, FlightProviderPort... providers) {
        return new AggregateFlightsService(new ProviderFanOut(List.of(providers), Duration.ofMillis(300), time, time),
                jobs, publisher, jobs, executor, CLOCK, UUID::randomUUID);
    }

    private static FakeProvider alphaWithTwoOffers() {
        return FakeProvider.answering(ALPHA, List.of(offer(ALPHA, "A1", madBcn(), eur("100")),
                offer(ALPHA, "A2", madBcn("VY", "1001", 30), eur("80"))));
    }

    @Test
    @DisplayName("start returns a PENDING job immediately and runs the fan-out in the background")
    void startIsAsynchronous() {
        var service = service(queued::add, alphaWithTwoOffers());

        AggregationJob job = service.start(REQUEST);

        assertThat(job.status()).isEqualTo(JobStatus.PENDING);
        assertThat(service.status(job.id())).get().extracting(AggregationJob::status).isEqualTo(JobStatus.PENDING);
        assertThat(publisher.batches).isEmpty();

        queued.forEach(Runnable::run);
        assertThat(service.status(job.id())).get().extracting(AggregationJob::status).isEqualTo(JobStatus.COMPLETED);
    }

    @Test
    @DisplayName("all providers answer: COMPLETED, one complete snapshot per provider (empty ones too), linked to the job and route")
    void completed() {
        var service = service(DIRECT, alphaWithTwoOffers(),
                FakeProvider.answering(BETA, List.of(offer(BETA, "B1", madBcn(), eur("90")))),
                FakeProvider.answering(GAMMA, List.of()));

        UUID jobId = service.start(REQUEST).id();
        AggregationJob done = service.status(jobId).orElseThrow();

        assertThat(done.status()).isEqualTo(JobStatus.COMPLETED);
        assertThat(done.offersReceived()).isEqualTo(3);
        assertThat(done.completedAt()).isEqualTo(CLOCK.instant());
        assertThat(publisher.batches).hasSize(3) // Gamma answered "no flights": that is a snapshot too (ADR-0005 rev 3)
                .allSatisfy(b -> {
                    assertThat(b.jobId()).isEqualTo(jobId);
                    assertThat(b.route()).isEqualTo(new com.ota.flights.application.port.out.RouteKey(airport("MAD"), airport("BCN"), DAY));
                    assertThat(b.correlationId()).isEqualTo(jobId.toString());
                });
        assertThat(publisher.batches).extracting(OfferBatch::eventId).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("one provider down: PARTIAL, the others' offers are still published")
    void partial() {
        var service = service(DIRECT, alphaWithTwoOffers(), FakeProvider.failing(BETA, "HTTP 500"),
                FakeProvider.hanging(GAMMA));

        AggregationJob done = service.status(service.start(REQUEST).id()).orElseThrow();

        assertThat(done.status()).isEqualTo(JobStatus.PARTIAL);
        assertThat(done.outcomes()).extracting(ProviderOutcome::status).containsExactly(
                ProviderOutcome.Status.SUCCEEDED, ProviderOutcome.Status.FAILED, ProviderOutcome.Status.TIMED_OUT);
        assertThat(publisher.batches).singleElement().satisfies(b -> assertThat(b.provider()).isEqualTo(ALPHA));
    }

    @Test
    @DisplayName("every provider down: FAILED with a reason, nothing published")
    void allDown() {
        var service = service(DIRECT, FakeProvider.failing(ALPHA, "500"), FakeProvider.failing(BETA, "503"));

        AggregationJob done = service.status(service.start(REQUEST).id()).orElseThrow();

        assertThat(done.status()).isEqualTo(JobStatus.FAILED);
        assertThat(done.failureReason()).isNotBlank();
        assertThat(publisher.batches).isEmpty();
    }

    @Test
    @DisplayName("every provider times out: FAILED, all outcomes TIMED_OUT, calls cancelled, nothing published")
    void allTimedOut() {
        FakeProvider alpha = FakeProvider.hanging(ALPHA);
        FakeProvider beta = FakeProvider.hanging(BETA);
        var service = service(DIRECT, alpha, beta);

        AggregationJob done = service.status(service.start(REQUEST).id()).orElseThrow();

        assertThat(done.status()).isEqualTo(JobStatus.FAILED);
        assertThat(done.failureReason()).isNotBlank();
        assertThat(done.outcomes()).extracting(ProviderOutcome::status)
                .containsOnly(ProviderOutcome.Status.TIMED_OUT);
        assertThat(alpha.lastFuture).isCancelled();
        assertThat(beta.lastFuture).isCancelled();
        assertThat(publisher.batches).isEmpty();
    }

    @Test
    @DisplayName("a batch that cannot be handed to the pipeline marks that provider FAILED")
    void publishFailure() {
        publisher.failFor = BETA;
        var service = service(DIRECT, alphaWithTwoOffers(), FakeProvider.answering(BETA, List.of(offer(BETA, "B1", madBcn(), eur("90")))));

        AggregationJob done = service.status(service.start(REQUEST).id()).orElseThrow();

        assertThat(done.status()).isEqualTo(JobStatus.PARTIAL);
        assertThat(done.outcomes().get(1).status()).isEqualTo(ProviderOutcome.Status.FAILED);
        assertThat(done.outcomes().get(1).error()).contains("publish");
    }

    @Test
    @DisplayName("subscribers see PENDING -> RUNNING -> final, and a broken notifier does not fail the job")
    void notifications() {
        var service = service(DIRECT, alphaWithTwoOffers());
        service.start(REQUEST);
        assertThat(jobs.notified).extracting(AggregationJob::status)
                .containsExactly(JobStatus.PENDING, JobStatus.RUNNING, JobStatus.COMPLETED);

        jobs.notifierFails = true;
        AggregationJob job = service.start(REQUEST);
        assertThat(service.status(job.id())).get().extracting(AggregationJob::status).isEqualTo(JobStatus.COMPLETED);
    }

    @Test
    @DisplayName("when the worker pool is saturated the job is FAILED immediately instead of queuing forever")
    void saturated() {
        Executor full = r -> {
            throw new RejectedExecutionException("pool full");
        };
        AggregationJob job = service(full, alphaWithTwoOffers()).start(REQUEST);
        assertThat(job.status()).isEqualTo(JobStatus.FAILED);
        assertThat(job.failureReason()).contains("capacity");
        assertThat(job.rejectedForCapacity()).as("clients can tell it to retry (HTTP 503)").isTrue();
        assertThat(jobs.saved.get(job.id()).status()).isEqualTo(JobStatus.FAILED);
    }

    @Test
    @DisplayName("a job that failed for any other reason is not a capacity rejection")
    void otherFailureIsNotCapacity() {
        AggregationJob failed = AggregationJob.pending(java.util.UUID.randomUUID(), REQUEST, java.time.Instant.EPOCH)
                .running().fail("internal error: X", java.time.Instant.EPOCH);
        assertThat(failed.rejectedForCapacity()).isFalse();
    }

    @Test
    @DisplayName("an unexpected error during the run fails the job instead of leaving it RUNNING")
    void unexpectedError() {
        jobs = new Recorders.Jobs() {
            private int saves;

            @Override
            public void save(AggregationJob job) {
                if (job.status() == JobStatus.COMPLETED && saves++ == 0) {
                    throw new IllegalStateException("db hiccup");
                }
                super.save(job);
            }
        };
        var service = service(DIRECT, alphaWithTwoOffers());
        AggregationJob job = service.start(REQUEST);
        assertThat(service.status(job.id())).get().extracting(AggregationJob::status).isEqualTo(JobStatus.FAILED);
    }

    @Test
    @DisplayName("rejects a past departure date (400)")
    void pastDate() {
        var service = service(DIRECT, alphaWithTwoOffers());
        assertThatThrownBy(() -> service.start(new AggregationRequest(airport("MAD"), airport("BCN"), DAY.minusYears(1))))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    @DisplayName("rejects origin equal to destination (400)")
    void sameAirports() {
        var service = service(DIRECT, alphaWithTwoOffers());
        assertThatThrownBy(() -> service.start(new AggregationRequest(airport("MAD"), airport("MAD"), DAY)))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    @DisplayName("rejects an airport outside the catalog (400), naming each unknown field")
    void unknownAirport() {
        var service = new AggregateFlightsService(new ProviderFanOut(List.of(alphaWithTwoOffers()), Duration.ofMillis(300),
                time, time), jobs, publisher, jobs, DIRECT, CLOCK, UUID::randomUUID,
                AirportCatalog.of(List.of("MAD", "BCN")));
        assertThatThrownBy(() -> service.start(new AggregationRequest(airport("XYZ"), airport("JFK"), DAY)))
                .isInstanceOf(InvalidRequestException.class)
                .extracting(e -> ((InvalidRequestException) e).fieldErrors())
                .isEqualTo(java.util.Map.of("origin", AirportCatalog.UNSUPPORTED, "destination", AirportCatalog.UNSUPPORTED));
        assertThat(jobs.saved).isEmpty();

        assertThat(service.start(REQUEST).status()).isNotNull(); // MAD-BCN is in the catalog
        assertThat(service.start(new AggregationRequest(airport("mad"), airport("bcn"), DAY)).status())
                .as("lower-case codes match the catalog").isNotNull();
        assertThatThrownBy(() -> service.start(new AggregationRequest(airport("XYZ"), airport("XYZ"), DAY)))
                .extracting(e -> ((InvalidRequestException) e).fieldErrors())
                .as("the unsupported airport is reported, not the equality")
                .isEqualTo(java.util.Map.of("origin", AirportCatalog.UNSUPPORTED, "destination", AirportCatalog.UNSUPPORTED));
    }

    @Test
    @DisplayName("a job already failed by the abandoned-job sweeper is not overwritten, announced or run by the late executor")
    void sweeperWins() {
        List<Runnable> queued = new java.util.ArrayList<>();
        FakeProvider alpha = alphaWithTwoOffers();
        var service = service(queued::add, alpha);
        AggregationJob job = service.start(REQUEST);
        jobs.save(job.fail("abandoned", CLOCK.instant())); // the sweeper got there first
        jobs.notified.clear();

        queued.forEach(Runnable::run);

        assertThat(service.status(job.id()).orElseThrow().status()).isEqualTo(JobStatus.FAILED);
        assertThat(jobs.notified).isEmpty();
        assertThat(alpha.calls).as("a FAILED job must not call providers").isZero();
        assertThat(publisher.batches).as("nor publish offers the client was told failed").isEmpty();
    }

    @Test
    @DisplayName("unknown job id gives empty")
    void unknownJob() {
        assertThat(service(DIRECT, alphaWithTwoOffers()).status(UUID.randomUUID())).isEmpty();
    }
}
