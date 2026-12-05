package com.ota.flights.application.contract;

import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.job.JobStatus;
import com.ota.flights.application.job.ProviderOutcome;
import com.ota.flights.application.port.in.AggregationRequest;
import com.ota.flights.application.port.out.AggregationJobRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.BETA;
import static com.ota.flights.application.Fixtures.CLOCK;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.airport;
import static org.assertj.core.api.Assertions.assertThat;

public abstract class AggregationJobRepositoryContract {

    private static final AggregationRequest REQUEST = new AggregationRequest(airport("MAD"), airport("BCN"), DAY);

    protected abstract AggregationJobRepository repository();

    private static AggregationJob pending() {
        return AggregationJob.pending(UUID.randomUUID(), REQUEST, CLOCK.instant());
    }

    @Test
    @DisplayName("a job round-trips with its outcomes, status and timestamps")
    void roundTrip() {
        AggregationJob running = pending().running();
        repository().save(running);
        AggregationJob done = running.finish(List.of(ProviderOutcome.succeeded(ALPHA, 3, 1, Duration.ofMillis(120)),
                ProviderOutcome.failed(BETA, Duration.ofMillis(900), "HTTP 500")), CLOCK.instant().plusSeconds(2));
        assertThat(repository().saveIfUnfinished(done)).isTrue();

        assertThat(repository().findById(done.id())).contains(done);
        assertThat(repository().findById(UUID.randomUUID())).isEmpty();
    }

    @Test
    @DisplayName("compare-and-set: no transition is stored once the job is final")
    void compareAndSet() {
        AggregationJob running = pending().running();
        repository().save(running);
        assertThat(repository().saveIfUnfinished(running.fail("abandoned", CLOCK.instant()))).isTrue();

        assertThat(repository().saveIfUnfinished(running.finish(List.of(), CLOCK.instant()))).isFalse();
        assertThat(repository().findById(running.id()).orElseThrow().status()).isEqualTo(JobStatus.FAILED);
    }

    @Test
    @DisplayName("unfinished jobs are listed by creation time; finished jobs are purged after retention")
    void sweeperQueries() {
        AggregationJob stuck = pending().running();
        AggregationJob finished = pending().running().fail("x", CLOCK.instant());
        repository().save(stuck);
        repository().save(finished);

        assertThat(repository().findUnfinishedCreatedBefore(CLOCK.instant().plusSeconds(1), 10))
                .extracting(AggregationJob::id).containsExactly(stuck.id());
        assertThat(repository().findUnfinishedCreatedBefore(CLOCK.instant(), 10)).isEmpty();
        assertThat(repository().deleteFinishedBefore(CLOCK.instant().plusSeconds(1), 10)).isEqualTo(1);
        assertThat(repository().findById(finished.id())).isEmpty();
        assertThat(repository().findById(stuck.id())).isPresent();
    }
}
