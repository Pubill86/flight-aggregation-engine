package com.ota.flights.application.contract;

import com.ota.flights.application.port.out.ProviderOfferKey;
import com.ota.flights.application.port.out.ProviderOfferRepository;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.OfferGroupKey;
import com.ota.flights.domain.model.ProviderOffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.BETA;
import static com.ota.flights.application.Fixtures.CLOCK;
import static com.ota.flights.application.Fixtures.T0;
import static com.ota.flights.application.Fixtures.eur;
import static com.ota.flights.application.Fixtures.madBcn;
import static com.ota.flights.application.Fixtures.madJfk;
import static com.ota.flights.application.Fixtures.offer;
import static com.ota.flights.application.Fixtures.usd;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Behaviour every {@link ProviderOfferRepository} must have (ADR-0005 rev 3, ADR-0007). Extended by the
 * in-memory fake and by the PostgreSQL adapter's Testcontainers test, so both are held to the same rules.
 */
public abstract class ProviderOfferRepositoryContract {

    protected static final Instant T1 = CLOCK.instant();
    protected static final Instant T2 = T1.plus(Duration.ofMinutes(10));

    protected abstract ProviderOfferRepository repository();

    /** Runs {@code work} in one transaction (lock calls require one). The fake runs it directly. */
    protected <T> T inTransaction(Supplier<T> work) {
        return work.get();
    }

    private void inTransaction(Runnable work) {
        inTransaction(() -> {
            work.run();
            return null;
        });
    }

    private final ProviderOffer a1 = offer(ALPHA, "A1", madBcn(), eur("80.50"));
    private final ProviderOffer a2 = offer(ALPHA, "A2", madBcn("VY", "1001", 60), usd("99.99"));
    private final ProviderOffer b1 = offer(BETA, "B1", madBcn(), eur("75"));

    private RouteKey madBcnRoute() {
        return RouteKey.of(a1);
    }

    @Test
    @DisplayName("upserted quotes round-trip exactly (offsets, prices, fares) with their fetch time")
    void roundTrip() {
        inTransaction(() -> repository().upsertAll(List.of(a1, a2), T1));

        assertThat(repository().findByKeys(List.of(ProviderOfferKey.of(a1), ProviderOfferKey.of(a2))))
                .containsExactlyInAnyOrder(a1, a2);
        assertThat(repository().findByKeys(List.of(ProviderOfferKey.of(a1))).getFirst().itinerary().legs().getFirst()
                .departure()).isEqualTo(T0);
        assertThat(repository().fetchedAtOf(List.of(ProviderOfferKey.of(a1), ProviderOfferKey.of(b1))))
                .containsOnlyKeys(ProviderOfferKey.of(a1)).containsValue(T1);
    }

    @Test
    @DisplayName("upsert replaces by key: a re-quote may change price, group and fetch time")
    void upsertReplaces() {
        inTransaction(() -> repository().upsertAll(List.of(a1), T1));
        ProviderOffer moved = offer(ALPHA, "A1", madJfk(), eur("300"));
        inTransaction(() -> repository().upsertAll(List.of(moved), T2));

        assertThat(repository().findByKeys(List.of(ProviderOfferKey.of(a1)))).containsExactly(moved);
        assertThat(repository().findByGroupKeys(List.of(a1.groupKey()))).isEmpty();
        assertThat(repository().findByGroupKeys(List.of(moved.groupKey()))).containsExactly(moved);
        assertThat(repository().fetchedAtOf(List.of(ProviderOfferKey.of(a1)))).containsValue(T2);
    }

    @Test
    @DisplayName("findByGroupKeys returns every provider's quote of the group; unknown keys give nothing")
    void byGroup() {
        inTransaction(() -> {
            repository().upsertAll(List.of(a1), T1);
            repository().upsertAll(List.of(b1), T1);
        });
        assertThat(repository().findByGroupKeys(List.of(a1.groupKey()))).containsExactlyInAnyOrder(a1, b1);
        assertThat(repository().findByKeys(List.of(new ProviderOfferKey(ALPHA, "nope")))).isEmpty();
        assertThat(repository().fetchedAtOf(List.of())).isEmpty();
    }

    @Test
    @DisplayName("withdrawal candidates: this provider, this route, fetched strictly before the given time")
    void withdrawalCandidates() {
        inTransaction(() -> {
            repository().upsertAll(List.of(a1), T1);
            repository().upsertAll(List.of(a2), T2);
            repository().upsertAll(List.of(b1), T1);
            repository().upsertAll(List.of(offer(ALPHA, "A9", madJfk(), eur("300"))), T1);
        });

        assertThat(repository().findKeysByProviderAndRoute(ALPHA, madBcnRoute(), T2))
                .containsExactly(ProviderOfferKey.of(a1));
    }

    @Test
    @DisplayName("withdrawLocked deletes only rows matching provider, route, locked group and age, and returns them")
    void withdrawLocked() {
        ProviderOffer elsewhere = offer(ALPHA, "A9", madJfk(), eur("300"));
        inTransaction(() -> {
            repository().upsertAll(List.of(a1, a2, elsewhere), T1);
            repository().upsertAll(List.of(b1), T1);
        });
        List<ProviderOfferKey> candidates = List.of(ProviderOfferKey.of(a1), ProviderOfferKey.of(a2),
                ProviderOfferKey.of(b1), ProviderOfferKey.of(elsewhere));

        List<ProviderOffer> deleted = inTransaction(() -> {
            repository().lockGroups(List.of(a1.groupKey(), elsewhere.groupKey()));
            // a2's group is not locked: it must survive even though it matches provider, route and age
            return repository().withdrawLocked(ALPHA, madBcnRoute(), candidates,
                    List.of(a1.groupKey(), elsewhere.groupKey()), T2);
        });

        assertThat(deleted).containsExactly(a1);
        assertThat(repository().findByKeys(candidates)).containsExactlyInAnyOrder(a2, b1, elsewhere);
    }

    @Test
    @DisplayName("withdrawLocked keeps a candidate refreshed at or after the given time")
    void withdrawKeepsFresh() {
        inTransaction(() -> repository().upsertAll(List.of(a1), T2));

        List<ProviderOffer> deleted = inTransaction(() -> {
            repository().lockGroups(List.of(a1.groupKey()));
            return repository().withdrawLocked(ALPHA, madBcnRoute(), List.of(ProviderOfferKey.of(a1)),
                    List.of(a1.groupKey()), T2);
        });

        assertThat(deleted).isEmpty();
        assertThat(repository().findByKeys(List.of(ProviderOfferKey.of(a1)))).containsExactly(a1);
    }

    @Test
    @DisplayName("expiry: stale keys are listed with a limit; expireLocked deletes only locked, still-stale rows")
    void expiry() {
        inTransaction(() -> {
            repository().upsertAll(List.of(a1, a2), T1);
            repository().upsertAll(List.of(b1), T2);
        });

        assertThat(repository().findStaleKeys(T2, 10)).containsExactlyInAnyOrder(ProviderOfferKey.of(a1), ProviderOfferKey.of(a2));
        assertThat(repository().findStaleKeys(T2, 1)).hasSize(1);

        List<ProviderOffer> deleted = inTransaction(() -> {
            repository().lockGroups(List.of(a1.groupKey()));
            return repository().expireLocked(List.of(ProviderOfferKey.of(a1), ProviderOfferKey.of(a2), ProviderOfferKey.of(b1)),
                    List.of(a1.groupKey()), T2);
        });

        assertThat(deleted).containsExactly(a1);
        assertThat(repository().findByGroupKeys(List.of(a1.groupKey(), a2.groupKey()))).containsExactlyInAnyOrder(a2, b1);
    }

    @Test
    @DisplayName("departed groups are found by first departure and deleted as whole groups")
    void departed() {
        inTransaction(() -> repository().upsertAll(List.of(a1, a2), T1));
        inTransaction(() -> repository().upsertAll(List.of(b1), T1));
        Instant afterFirst = T0.toInstant().plus(Duration.ofMinutes(30));

        List<OfferGroupKey> departed = repository().findDepartedGroupKeys(afterFirst, 10);

        assertThat(departed).containsExactly(a1.groupKey());
        inTransaction(() -> {
            repository().lockGroups(departed);
            repository().deleteGroupsLocked(departed);
        });
        assertThat(repository().findByGroupKeys(List.of(a1.groupKey(), a2.groupKey()))).containsExactly(a2);
    }

    @Test
    @DisplayName("locks are re-entrant within a transaction, and deleteByKeys removes rows")
    void reentrantAndDelete() {
        inTransaction(() -> repository().upsertAll(List.of(a1), T1));
        inTransaction(() -> {
            repository().lockGroups(List.of(a1.groupKey()));
            repository().lockGroups(List.of(a1.groupKey(), a2.groupKey()));
            repository().deleteByKeys(List.of(ProviderOfferKey.of(a1)));
        });
        assertThat(repository().findByKeys(List.of(ProviderOfferKey.of(a1)))).isEmpty();
    }
}
