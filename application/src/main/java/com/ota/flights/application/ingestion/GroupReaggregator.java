package com.ota.flights.application.ingestion;

import com.ota.flights.application.port.out.FlightOfferRepository;
import com.ota.flights.application.port.out.OfferChange;
import com.ota.flights.application.port.out.OfferChangeNotifier;
import com.ota.flights.application.port.out.ProviderOfferKey;
import com.ota.flights.application.port.out.ProviderOfferRepository;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.aggregation.AggregationResult;
import com.ota.flights.domain.aggregation.FlightAggregationService;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.domain.model.OfferGroupKey;
import com.ota.flights.domain.model.ProviderOffer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The shared steps of every writer (ADR-0005 rev 3 write invariant): lock until stable, re-aggregate locked
 * groups from stored quotes, and diff/write the read model with change notifications. Must run inside a
 * {@code UnitOfWork}.
 */
final class GroupReaggregator {

    private final FlightAggregationService aggregation;
    private final ProviderOfferRepository providerOffers;
    private final FlightOfferRepository flightOffers;
    private final OfferChangeNotifier notifier;

    GroupReaggregator(FlightAggregationService aggregation, ProviderOfferRepository providerOffers,
                      FlightOfferRepository flightOffers, OfferChangeNotifier notifier) {
        this.aggregation = Objects.requireNonNull(aggregation, "aggregation");
        this.providerOffers = Objects.requireNonNull(providerOffers, "providerOffers");
        this.flightOffers = Objects.requireNonNull(flightOffers, "flightOffers");
        this.notifier = Objects.requireNonNull(notifier, "notifier");
    }

    /**
     * Adds the groups the {@code followed} quotes are stored in to {@code groups}, locks them, then (under lock)
     * re-reads where the followed quotes are and locks any new groups, repeating until the set is stable.
     * Re-reading after locking closes the race in which another transaction moves one of those quotes between this
     * method's read and its lock. Terminates because the set only grows and is bounded.
     */
    void lockUntilStable(Set<OfferGroupKey> groups, Collection<ProviderOfferKey> followed) {
        Set<OfferGroupKey> locked = new HashSet<>();
        if (!followed.isEmpty()) { // discovery read; confirmed under lock below
            providerOffers.findByKeys(followed).forEach(stored -> groups.add(stored.groupKey()));
        }
        while (true) {
            List<OfferGroupKey> toLock = groups.stream().filter(g -> !locked.contains(g)).toList();
            if (toLock.isEmpty()) {
                return;
            }
            providerOffers.lockGroups(toLock);
            locked.addAll(toLock);
            if (!followed.isEmpty()) {
                providerOffers.findByKeys(followed).forEach(stored -> groups.add(stored.groupKey()));
            }
        }
    }

    /** Aggregates the (locked) groups from their stored quotes plus {@code newest}, appended last so they win. */
    AggregationResult aggregate(Collection<OfferGroupKey> groups, List<ProviderOffer> newest) {
        List<ProviderOffer> candidates = new ArrayList<>(groups.isEmpty() ? List.of() : providerOffers.findByGroupKeys(groups));
        candidates.addAll(newest);
        return aggregation.aggregate(candidates);
    }

    /**
     * Writes the read model of the (locked) groups: creates, updates materially changed and removes offers, and
     * notifies the changes. With {@code stampAll}, every computed offer is stamped with the result's rates version
     * even when nothing material changed (re-pricing, ADR-0005 rev 3 issue 3), without a change event.
     */
    Changes write(Collection<OfferGroupKey> groups, AggregationResult result, UUID causationId, boolean stampAll) {
        Map<FlightOfferId, FlightOffer> existing = groups.isEmpty() ? Map.of()
                : flightOffers.findByIds(groups.stream().map(OfferGroupKey::offerId).toList())
                .stream().collect(Collectors.toMap(FlightOffer::id, Function.identity()));
        Map<FlightOfferId, FlightOffer> computed = new LinkedHashMap<>();
        result.offers().forEach(o -> computed.put(o.id(), o));

        List<OfferChange> changes = new ArrayList<>();
        List<FlightOffer> toUpsert = new ArrayList<>();
        List<FlightOfferId> unchanged = new ArrayList<>();
        for (FlightOffer offer : computed.values()) {
            FlightOffer before = existing.get(offer.id());
            if (before == null) {
                changes.add(new OfferChange(OfferChange.Type.CREATED, offer.id(), RouteKey.of(offer), departure(offer), null, offer.finalPrice()));
                toUpsert.add(offer);
            } else if (materiallyChanged(before, offer)) {
                changes.add(new OfferChange(OfferChange.Type.UPDATED, offer.id(), RouteKey.of(offer), departure(offer),
                        before.finalPrice(), offer.finalPrice()));
                toUpsert.add(offer);
            } else {
                unchanged.add(offer.id());
            }
        }
        List<FlightOfferId> toDelete = new ArrayList<>();
        for (FlightOffer before : existing.values()) {
            if (!computed.containsKey(before.id())) {
                changes.add(new OfferChange(OfferChange.Type.REMOVED, before.id(), RouteKey.of(before), departure(before), before.finalPrice(), null));
                toDelete.add(before.id());
            }
        }
        if (!toUpsert.isEmpty()) {
            flightOffers.upsertAll(toUpsert, result.ratesVersion());
        }
        if (stampAll && !unchanged.isEmpty()) {
            flightOffers.stampRatesVersion(unchanged, result.ratesVersion());
        }
        if (!toDelete.isEmpty()) {
            flightOffers.deleteByIds(toDelete);
        }
        if (!changes.isEmpty()) {
            notifier.offersChanged(causationId, changes);
        }
        return new Changes(changes);
    }

    /**
     * Compares what a customer and the search index see, not object identity: the persistence adapter may not
     * round-trip every field identically (e.g. BigDecimal scale or time offsets).
     */
    private static java.time.Instant departure(FlightOffer offer) {
        return offer.itinerary().legs().getFirst().departure().toInstant();
    }

    private static boolean materiallyChanged(FlightOffer before, FlightOffer after) {
        return !before.finalPrice().equals(after.finalPrice())
                || !before.basePrice().equals(after.basePrice())
                || before.offerCount() != after.offerCount()
                || !ProviderOfferKey.of(before.selectedOffer()).equals(ProviderOfferKey.of(after.selectedOffer()))
                || !before.selectedOffer().basePrice().equals(after.selectedOffer().basePrice());
    }

    record Changes(List<OfferChange> list) {

        static final Changes NONE = new Changes(List.of());

        Changes {
            list = List.copyOf(list);
        }

        int count(OfferChange.Type type) {
            return (int) list.stream().filter(c -> c.type() == type).count();
        }

        Set<RouteKey> routes() {
            return list.stream().map(OfferChange::route).collect(Collectors.toCollection(LinkedHashSet::new));
        }

        Changes plus(Changes other) {
            List<OfferChange> all = new ArrayList<>(list);
            all.addAll(other.list);
            return new Changes(all);
        }
    }
}
