package com.ota.flights.application.ingestion;

import com.ota.flights.application.port.in.IngestFlightsUseCase;
import com.ota.flights.application.port.in.IngestResult;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.application.port.out.FlightOfferRepository;
import com.ota.flights.application.port.out.IdempotencyGuard;
import com.ota.flights.application.port.out.OfferChange;
import com.ota.flights.application.port.out.OfferChangeNotifier;
import com.ota.flights.application.port.out.ProcessedEventRepository;
import com.ota.flights.application.port.out.ProviderOfferKey;
import com.ota.flights.application.port.out.ProviderOfferRepository;
import com.ota.flights.application.port.out.ProviderSnapshotRepository;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.application.port.out.SearchCachePort;
import com.ota.flights.application.port.out.UnitOfWork;
import com.ota.flights.domain.aggregation.AggregationResult;
import com.ota.flights.domain.aggregation.FlightAggregationService;
import com.ota.flights.domain.aggregation.RejectedOffer;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.domain.model.OfferGroupKey;
import com.ota.flights.domain.model.ProviderOffer;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Applies one provider snapshot (a complete answer for one route) to the read model, exactly once in effect
 * (ADR-0005 rev 3, ADR-0007):
 * <ol>
 *   <li>Redis reservation (fast path, skipped if Redis is down), then the durable processed-event check;</li>
 *   <li>in one transaction: reject batches older than the maximum quote age or than the snapshot already
 *       applied for the provider and route; lock every affected group (the batch's, the previous groups of its
 *       quotes, and those of the provider's quotes on the route that the batch no longer contains); drop batch
 *       quotes older than the stored ones; withdraw the missing quotes; re-aggregate; persist changed offers;
 *       record changes and the event;</li>
 *   <li>after commit: complete the reservation and evict the affected cached routes.</li>
 * </ol>
 * On failure the reservation is released and nothing is recorded, so a redelivery retries cleanly.
 */
public final class IngestFlightsService implements IngestFlightsUseCase {

    private static final Logger LOG = Logger.getLogger(IngestFlightsService.class.getName());

    private final FlightAggregationService aggregation;
    private final ProviderOfferRepository providerOffers;
    private final FlightOfferRepository flightOffers;
    private final ProviderSnapshotRepository snapshots;
    private final ProcessedEventRepository processedEvents;
    private final IdempotencyGuard guard;
    private final UnitOfWork unitOfWork;
    private final SearchCachePort cache;
    private final OfferChangeNotifier notifier;
    private final Clock clock;
    private final IdempotencySettings settings;
    private final QuoteFreshness freshness;
    private final GroupReaggregator groups;

    public IngestFlightsService(FlightAggregationService aggregation, ProviderOfferRepository providerOffers,
                                FlightOfferRepository flightOffers, ProviderSnapshotRepository snapshots,
                                ProcessedEventRepository processedEvents, IdempotencyGuard guard, UnitOfWork unitOfWork,
                                SearchCachePort cache, OfferChangeNotifier notifier, Clock clock,
                                IdempotencySettings settings, QuoteFreshness freshness) {
        this.aggregation = Objects.requireNonNull(aggregation, "aggregation");
        this.providerOffers = Objects.requireNonNull(providerOffers, "providerOffers");
        this.flightOffers = Objects.requireNonNull(flightOffers, "flightOffers");
        this.snapshots = Objects.requireNonNull(snapshots, "snapshots");
        this.processedEvents = Objects.requireNonNull(processedEvents, "processedEvents");
        this.guard = Objects.requireNonNull(guard, "guard");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
        this.cache = Objects.requireNonNull(cache, "cache");
        this.notifier = Objects.requireNonNull(notifier, "notifier");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.freshness = Objects.requireNonNull(freshness, "freshness");
        this.groups = new GroupReaggregator(aggregation, providerOffers, flightOffers, notifier);
    }

    @Override
    public IngestResult ingest(OfferBatch batch) {
        Objects.requireNonNull(batch, "batch");
        String key = batch.eventId().toString();

        switch (reserve(key)) {
            case ALREADY_COMPLETED -> {
                return IngestResult.duplicate();
            }
            case IN_PROGRESS -> {
                return IngestResult.inProgress();
            }
            case ACQUIRED -> {
                // continue below
            }
        }

        Outcome outcome;
        try {
            if (processedEvents.exists(batch.eventId())) {
                safely(() -> guard.complete(key, settings.completedTtl()), "complete idempotency reservation " + key);
                return IngestResult.duplicate();
            }
            outcome = unitOfWork.inTransaction(() -> apply(batch));
        } catch (RuntimeException e) {
            safely(() -> guard.release(key), "release idempotency reservation " + key);
            throw e;
        }

        safely(() -> guard.complete(key, settings.completedTtl()), "complete idempotency reservation " + key);
        if (!outcome.routes().isEmpty()) {
            safely(() -> cache.evictRoutes(outcome.routes()), "evict search cache for " + outcome.routes());
        }
        return outcome.result();
    }

    /** The guard is an optimization: if Redis is unavailable, proceed and rely on the durable check (ADR-0007). */
    private IdempotencyGuard.Reservation reserve(String key) {
        try {
            return guard.tryAcquire(key, settings.reservationTtl());
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "idempotency guard unavailable for " + key + "; relying on the durable check", e);
            return IdempotencyGuard.Reservation.ACQUIRED;
        }
    }

    private Outcome apply(OfferBatch batch) {
        Instant now = clock.instant();
        // 0. Freshness: a batch older than the maximum quote age, or than a snapshot already applied for this
        //    provider and route, must not change anything (no resurrection of withdrawn quotes). The snapshot
        //    mark is the first write, so its row lock also serializes batches of the same route.
        if (batch.fetchedAt().isBefore(now.minus(freshness.maxAge()))
                || !snapshots.advance(batch.provider(), batch.route(), batch.fetchedAt())) {
            processedEvents.record(batch.eventId(), now);
            return new Outcome(IngestResult.stale(), Set.of());
        }

        // 1. Lock every affected group before reading any of them (write invariant, ADR-0005 rev 3).
        Set<ProviderOfferKey> batchKeys = batch.offers().stream().map(ProviderOfferKey::of)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<ProviderOfferKey> withdrawalCandidates = new LinkedHashSet<>(
                providerOffers.findKeysByProviderAndRoute(batch.provider(), batch.route(), batch.fetchedAt()));
        withdrawalCandidates.removeAll(batchKeys);
        Set<ProviderOfferKey> followed = new LinkedHashSet<>(batchKeys);
        followed.addAll(withdrawalCandidates);
        Set<OfferGroupKey> affected = new LinkedHashSet<>();
        batch.offers().forEach(o -> affected.add(o.groupKey()));
        groups.lockUntilStable(affected, followed);

        // 2. Version guard per quote: drop batch quotes whose stored quote is newer (moved between routes).
        Map<ProviderOfferKey, Instant> storedVersions = providerOffers.fetchedAtOf(batchKeys);
        List<ProviderOffer> fresh = batch.offers().stream()
                .filter(o -> !storedVersions.getOrDefault(ProviderOfferKey.of(o), Instant.MIN).isAfter(batch.fetchedAt()))
                .toList();
        int staleQuotes = batch.offers().size() - fresh.size();

        // 3. Withdraw this provider's quotes on this route that the (newer) snapshot no longer contains.
        List<ProviderOffer> withdrawn = withdrawalCandidates.isEmpty() ? List.of()
                : providerOffers.withdrawLocked(batch.provider(), batch.route(), withdrawalCandidates, affected,
                batch.fetchedAt());

        // 4. Re-aggregate the locked groups from stored quotes + the fresh batch quotes (appended last: newest wins).
        AggregationResult result = groups.aggregate(affected, fresh);

        // 5. Persist the batch's quotes: valid ones are upserted, invalid re-quotes withdraw the stored quote.
        Set<ProviderOfferKey> rejectedBatchKeys = result.rejected().stream().map(RejectedOffer::offer)
                .filter(fresh::contains).map(ProviderOfferKey::of)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        List<ProviderOffer> validBatchOffers = latestPerKey(fresh).stream()
                .filter(o -> !rejectedBatchKeys.contains(ProviderOfferKey.of(o))).toList();
        if (!validBatchOffers.isEmpty()) {
            providerOffers.upsertAll(validBatchOffers, batch.fetchedAt());
        }
        if (!rejectedBatchKeys.isEmpty()) {
            providerOffers.deleteByKeys(rejectedBatchKeys);
        }

        // 6. Diff and write the read model for the affected groups.
        GroupReaggregator.Changes changes = groups.write(affected, result, batch.eventId(), false);
        processedEvents.record(batch.eventId(), now);

        IngestResult ingest = new IngestResult(IngestResult.Status.PROCESSED, result.stats(), changes.count(OfferChange.Type.CREATED),
                changes.count(OfferChange.Type.UPDATED), changes.count(OfferChange.Type.REMOVED), withdrawn.size(), staleQuotes);
        return new Outcome(ingest, changes.routes());
    }

    private static List<ProviderOffer> latestPerKey(List<ProviderOffer> offers) {
        Map<ProviderOfferKey, ProviderOffer> latest = new LinkedHashMap<>();
        offers.forEach(o -> latest.put(ProviderOfferKey.of(o), o));
        return List.copyOf(latest.values());
    }

    private static void safely(Runnable action, String description) {
        try {
            action.run();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "could not " + description + " (data is committed; TTL bounds the impact)", e);
        }
    }

    private record Outcome(IngestResult result, Set<RouteKey> routes) {
    }
}
