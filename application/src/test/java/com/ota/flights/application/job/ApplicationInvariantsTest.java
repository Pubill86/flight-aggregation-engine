package com.ota.flights.application.job;

import com.ota.flights.application.port.in.AggregationRequest;
import com.ota.flights.application.port.in.IngestResult;
import com.ota.flights.application.port.in.InvalidRequestException;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.application.port.out.OfferChange;
import com.ota.flights.application.port.out.ProviderResponse;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.FlightOfferId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.BETA;
import static com.ota.flights.application.Fixtures.CLOCK;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.airport;
import static com.ota.flights.application.Fixtures.eur;
import static com.ota.flights.application.Fixtures.madBcn;
import static com.ota.flights.application.Fixtures.offer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Application value objects reject inconsistent state")
class ApplicationInvariantsTest {

    private static final AggregationRequest REQUEST = new AggregationRequest(airport("MAD"), airport("BCN"), DAY);
    private static final RouteKey ROUTE = new RouteKey(airport("MAD"), airport("BCN"), DAY);
    private static final FlightOfferId ID = new FlightOfferId(UUID.randomUUID());

    @Test
    @DisplayName("AggregationJob: only legal transitions; final status needs completedAt")
    void jobTransitions() {
        AggregationJob pending = AggregationJob.pending(UUID.randomUUID(), REQUEST, CLOCK.instant());
        AggregationJob running = pending.running();
        assertThatThrownBy(running::running).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> pending.finish(List.of(), CLOCK.instant())).isInstanceOf(IllegalStateException.class);

        AggregationJob done = running.finish(List.of(ProviderOutcome.succeeded(ALPHA, 1, 0, Duration.ZERO)), CLOCK.instant());
        assertThat(done.status()).isEqualTo(JobStatus.COMPLETED);
        assertThatThrownBy(() -> done.fail("x", CLOCK.instant())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new AggregationJob(UUID.randomUUID(), REQUEST, JobStatus.COMPLETED, List.of(), null,
                CLOCK.instant(), null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(JobStatus.RUNNING.isFinal()).isFalse();
    }

    @Test
    @DisplayName("ProviderOutcome: error present exactly when not succeeded; counters non-negative")
    void outcome() {
        assertThatThrownBy(() -> new ProviderOutcome(ALPHA, ProviderOutcome.Status.SUCCEEDED, 1, 0, Duration.ZERO, "err"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProviderOutcome(ALPHA, ProviderOutcome.Status.FAILED, 0, 0, Duration.ZERO, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ProviderOutcome.succeeded(ALPHA, -1, 0, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("OfferBatch: every offer must belong to the batch's provider and be on the batch's route")
    void batchProvider() {
        assertThatThrownBy(() -> new OfferBatch(UUID.randomUUID(), null, ALPHA, ROUTE, "c",
                List.of(offer(BETA, "B1", madBcn(), eur("1"))), CLOCK.instant())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OfferBatch(UUID.randomUUID(), null, ALPHA, ROUTE, "c",
                List.of(offer(ALPHA, "A1", com.ota.flights.application.Fixtures.madJfk(), eur("1"))), CLOCK.instant()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("MAD-JFK");
        assertThat(new OfferBatch(UUID.randomUUID(), null, ALPHA, ROUTE, "c", List.of(), CLOCK.instant()).offers()).isEmpty();
        assertThat(ROUTE.asKey()).isEqualTo("MAD-BCN-" + DAY);
    }

    @Test
    @DisplayName("OfferChange: prices must match the change type; the departure time is required")
    void change() {
        assertThatThrownBy(() -> new OfferChange(OfferChange.Type.CREATED, ID, ROUTE, CLOCK.instant(), eur("1"), eur("2")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OfferChange(OfferChange.Type.REMOVED, ID, ROUTE, CLOCK.instant(), eur("1"), eur("2")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OfferChange(OfferChange.Type.UPDATED, ID, ROUTE, CLOCK.instant(), null, eur("2")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OfferChange(OfferChange.Type.CREATED, ID, ROUTE, null, null, eur("2")))
                .isInstanceOf(NullPointerException.class).hasMessage("firstDepartureAt");
    }

    @Test
    @DisplayName("IngestResult: stats present exactly when processed")
    void ingestResult() {
        assertThatThrownBy(() -> new IngestResult(IngestResult.Status.PROCESSED, null, 0, 0, 0, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IngestResult(IngestResult.Status.STALE, null, 0, 0, 0, 0, -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(IngestResult.stale().status()).isEqualTo(IngestResult.Status.STALE);
    }

    @Test
    @DisplayName("InvalidRequestException needs at least one field error; ProviderResponse no negative counter")
    void misc() {
        assertThatThrownBy(() -> new InvalidRequestException(Map.of())).isInstanceOf(IllegalArgumentException.class);
        assertThat(new InvalidRequestException(Map.of("origin", "bad")).getMessage()).contains("origin");
        assertThatThrownBy(() -> new ProviderResponse(List.of(), -1)).isInstanceOf(IllegalArgumentException.class);
    }
}
