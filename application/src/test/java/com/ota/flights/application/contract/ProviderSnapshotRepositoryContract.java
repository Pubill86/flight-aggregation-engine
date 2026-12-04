package com.ota.flights.application.contract;

import com.ota.flights.application.port.out.ProviderSnapshotRepository;
import com.ota.flights.application.port.out.RouteKey;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.BETA;
import static com.ota.flights.application.Fixtures.CLOCK;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.airport;
import static org.assertj.core.api.Assertions.assertThat;

public abstract class ProviderSnapshotRepositoryContract {

    private static final RouteKey ROUTE = new RouteKey(airport("MAD"), airport("BCN"), DAY);
    private static final Instant T1 = CLOCK.instant();

    protected abstract ProviderSnapshotRepository repository();

    protected <T> T inTransaction(Supplier<T> work) {
        return work.get();
    }

    private boolean advance(com.ota.flights.domain.model.ProviderId provider, RouteKey route, Instant at) {
        return inTransaction(() -> repository().advance(provider, route, at));
    }

    @Test
    @DisplayName("the mark advances for the first, newer and equal snapshots, and refuses an older one")
    void monotonic() {
        assertThat(advance(ALPHA, ROUTE, T1)).isTrue();
        assertThat(advance(ALPHA, ROUTE, T1.plusSeconds(60))).isTrue();
        assertThat(advance(ALPHA, ROUTE, T1.plusSeconds(60))).isTrue();
        assertThat(advance(ALPHA, ROUTE, T1)).isFalse();
    }

    @Test
    @DisplayName("marks are independent per provider and per route")
    void independent() {
        advance(ALPHA, ROUTE, T1.plusSeconds(60));
        assertThat(advance(BETA, ROUTE, T1)).isTrue();
        assertThat(advance(ALPHA, new RouteKey(airport("MAD"), airport("BCN"), DAY.plusDays(1)), T1)).isTrue();
    }

    @Test
    @DisplayName("housekeeping deletes marks of past route dates only, at most limit per call")
    void retention() {
        advance(ALPHA, ROUTE, T1);
        advance(BETA, ROUTE, T1);
        RouteKey later = new RouteKey(airport("MAD"), airport("BCN"), DAY.plusDays(5));
        advance(ALPHA, later, T1);

        assertThat(repository().deleteRoutesBefore(DAY.plusDays(1), 1)).isEqualTo(1);
        assertThat(repository().deleteRoutesBefore(DAY.plusDays(1), 10)).isEqualTo(1);
        assertThat(advance(ALPHA, ROUTE, T1.minus(Duration.ofDays(1)))).as("mark gone: any snapshot is accepted").isTrue();
        assertThat(advance(ALPHA, later, T1.minusSeconds(1))).as("future route kept").isFalse();
    }
}
