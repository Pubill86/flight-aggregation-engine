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
import java.util.ArrayList;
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
 * Applies one provider batch to the read model, exactly once in effect (ADR-0005, ADR-0007):
 * <ol>
 *   <li>Redis reservation (fast path, skipped if Redis is down), then the durable processed-event check;</li>
 *   <li>in one transaction: lock the affected groups, load the stored quotes of every affected group, append the batch (last quote
 *       wins), re-run the domain aggregation, persist quotes and changed offers, record changes and the event;</li>
 *   <li>after commit: complete the reservation and evict the affected cached routes.</li>
 * </ol>
 * On failure the reservation is released and nothing is recorded, so a redelivery retries cleanly.
 */
public final class IngestFlightsService implements IngestFlightsUseCase {

    private static final Logger LOG = Logger.getLogger(IngestFlightsService.class.getName());

    private final FlightAggregationService aggregation;
    private final ProviderOfferRepository providerOffers;
    private final FlightOfferRepository flightOffers;
    private final ProcessedEventRepository processedEvents;
    private final IdempotencyGuard guard;
    private final UnitOfWork unitOfWork;
    private final SearchCachePort cache;
    private final OfferChangeNotifier notifier;
    private final Clock clock;
    private final IdempotencySettings settings;

    public IngestFlightsService(FlightAggregationService aggregation, ProviderOfferRepository providerOffers,
                                FlightOfferRepository flightOffers, ProcessedEventRepository processedEvents,
                                IdempotencyGuard guard, UnitOfWork unitOfWork, SearchCachePort cache,
                                OfferChangeNotifier notifier, Clock clock, IdempotencySettings settings) {
        this.aggregation = Objects.requireNonNull(aggregation, "aggregation");
        this.providerOffers = Objects.requireNonNull(providerOffers, "providerOffers");
        this.flightOffers = Objects.requireNonNull(flightOffers, "flightOffers");
        this.processedEvents = Objects.requireNonNull(processedEvents, "processedEvents");
        this.guard = Objects.requireNonNull(guard, "guard");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
        this.cache = Objects.requireNonNull(cache, "cache");
        this.notifier = Objects.requireNonNull(notifier, "notifier");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.settings = Objects.requireNonNull(settings, "settings");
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

    /** The guard is an optimisation: if Redis is unavailable, proceed and rely on the durable check (ADR-0007). */
    private IdempotencyGuard.Reservation reserve(String key) {
        try {
            return guard.tryAcquire(key, settings.reservationTtl());
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "idempotency guard unavailable for " + key + "; relying on the durable check", e);
            return IdempotencyGuard.Reservation.ACQUIRED;
        }
    }

    private Outcome apply(OfferBatch batch) {
        // 1. Lock the affected groups (new quotes' groups plus the previous groups of re-quoted offers) before
        //    reading them, so concurrent batches for the same group are applied one after another.
        Set<ProviderOfferKey> batchKeys = batch.offers().stream().map(ProviderOfferKey::of)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<OfferGroupKey> groups = lockAffectedGroups(batch, batchKeys);

        // 2. Re-aggregate those groups from stored quotes + the batch (appended last: the newest quote wins).
        List<ProviderOffer> candidates = new ArrayList<>(providerOffers.findByGroupKeys(groups));
        candidates.addAll(batch.offers());
        AggregationResult result = aggregation.aggregate(candidates);

        // 3. Persist the batch's quotes: valid ones are upserted, invalid re-quotes withdraw the stored quote.
        Set<ProviderOfferKey> rejectedBatchKeys = result.rejected().stream().map(RejectedOffer::offer)
                .filter(batch.offers()::contains).map(ProviderOfferKey::of)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        List<ProviderOffer> validBatchOffers = latestPerKey(batch.offers()).stream()
                .filter(o -> !rejectedBatchKeys.contains(ProviderOfferKey.of(o))).toList();
        providerOffers.upsertAll(validBatchOffers);
        if (!rejectedBatchKeys.isEmpty()) {
            providerOffers.deleteByKeys(rejectedBatchKeys);
        }

        // 4. Diff the read model for the affected groups.
        Map<FlightOfferId, FlightOffer> existing = flightOffers.findByIds(groups.stream().map(OfferGroupKey::offerId).toList())
                .stream().collect(Collectors.toMap(FlightOffer::id, Function.identity()));
        Map<FlightOfferId, FlightOffer> computed = new LinkedHashMap<>();
        result.offers().forEach(o -> computed.put(o.id(), o));

        List<OfferChange> changes = new ArrayList<>();
        List<FlightOffer> toUpsert = new ArrayList<>();
        for (FlightOffer offer : computed.values()) {
            FlightOffer before = existing.get(offer.id());
            if (before == null) {
                changes.add(new OfferChange(OfferChange.Type.CREATED, offer.id(), RouteKey.of(offer), null, offer.finalPrice()));
                toUpsert.add(offer);
            } else if (materiallyChanged(before, offer)) {
                changes.add(new OfferChange(OfferChange.Type.UPDATED, offer.id(), RouteKey.of(offer),
                        before.finalPrice(), offer.finalPrice()));
                toUpsert.add(offer);
            }
        }
        List<FlightOfferId> toDelete = new ArrayList<>();
        for (FlightOffer before : existing.values()) {
            if (!computed.containsKey(before.id())) {
                changes.add(new OfferChange(OfferChange.Type.REMOVED, before.id(), RouteKey.of(before), before.finalPrice(), null));
                toDelete.add(before.id());
            }
        }
        if (!toUpsert.isEmpty()) {
            flightOffers.upsertAll(toUpsert);
        }
        if (!toDelete.isEmpty()) {
            flightOffers.deleteByIds(toDelete);
        }
        if (!changes.isEmpty()) {
            notifier.offersChanged(batch.eventId(), changes);
        }
        processedEvents.record(batch.eventId(), clock.instant());

        int created = (int) changes.stream().filter(c -> c.type() == OfferChange.Type.CREATED).count();
        int updated = (int) changes.stream().filter(c -> c.type() == OfferChange.Type.UPDATED).count();
        Set<RouteKey> routes = changes.stream().map(OfferChange::route).collect(Collectors.toCollection(LinkedHashSet::new));
        return new Outcome(new IngestResult(IngestResult.Status.PROCESSED, result.stats(), created, updated, toDelete.size()),
                routes);
    }

    /**
     * Locks the batch's groups, then (under lock) reads where its quotes are currently stored and locks those
     * previous groups too, repeating until the set is stable. Re-reading after locking closes the race in which
     * another transaction moves one of our quotes between the read and the lock. Terminates because the set
     * only grows and is bounded by the batch size.
     */
    private Set<OfferGroupKey> lockAffectedGroups(OfferBatch batch, Set<ProviderOfferKey> batchKeys) {
        Set<OfferGroupKey> groups = new LinkedHashSet<>();
        batch.offers().forEach(o -> groups.add(o.groupKey()));
        Set<OfferGroupKey> locked = new HashSet<>();
        while (true) {
            List<OfferGroupKey> toLock = groups.stream().filter(g -> !locked.contains(g)).toList();
            if (toLock.isEmpty()) {
                return groups;
            }
            providerOffers.lockGroups(toLock);
            locked.addAll(toLock);
            providerOffers.findByKeys(batchKeys).forEach(previous -> groups.add(previous.groupKey()));
        }
    }

    /**
     * Compares what a customer and the search index see, not object identity: the persistence adapter may not
     * round-trip every field identically (e.g. BigDecimal scale or time offsets).
     */
    private static boolean materiallyChanged(FlightOffer before, FlightOffer after) {
        return !before.finalPrice().equals(after.finalPrice())
                || !before.basePrice().equals(after.basePrice())
                || before.offerCount() != after.offerCount()
                || !ProviderOfferKey.of(before.selectedOffer()).equals(ProviderOfferKey.of(after.selectedOffer()))
                || !before.selectedOffer().basePrice().equals(after.selectedOffer().basePrice());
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
