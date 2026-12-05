package com.ota.flights.application.ingestion;

import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.port.in.MaintenanceResult;
import com.ota.flights.application.port.in.MaintenanceUseCase;
import com.ota.flights.application.port.out.AggregationJobRepository;
import com.ota.flights.application.port.out.FlightOfferRepository;
import com.ota.flights.application.port.out.OfferChangeNotifier;
import com.ota.flights.application.port.out.ProcessedEventRepository;
import com.ota.flights.application.port.out.ProviderOfferKey;
import com.ota.flights.application.port.out.ProviderOfferRepository;
import com.ota.flights.application.port.out.ProviderSnapshotRepository;
import com.ota.flights.application.port.out.RatesVersionStore;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.application.port.out.SearchCachePort;
import com.ota.flights.application.port.out.UnitOfWork;
import com.ota.flights.domain.aggregation.FlightAggregationService;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.domain.model.OfferGroupKey;
import com.ota.flights.domain.model.ProviderOffer;
import com.ota.flights.domain.pricing.ExchangeRates;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Offer-lifecycle maintenance (ADR-0005 rev 3). Every task that changes quotes follows the write invariant
 * through {@link GroupReaggregator}: candidates → lock until stable → delete by key, full predicate and locked
 * group → re-aggregate exactly the groups of the rows deleted. One transaction per page; cache eviction after
 * each commit.
 */
public final class MaintenanceService implements MaintenanceUseCase {

    private static final Logger LOG = Logger.getLogger(MaintenanceService.class.getName());

    private final GroupReaggregator groups;
    private final ProviderOfferRepository providerOffers;
    private final FlightOfferRepository flightOffers;
    private final ProviderSnapshotRepository snapshots;
    private final ProcessedEventRepository processedEvents;
    private final AggregationJobRepository jobs;
    private final RatesVersionStore ratesVersions;
    private final ExchangeRates rates;
    private final UnitOfWork unitOfWork;
    private final SearchCachePort cache;
    private final Clock clock;
    private final QuoteFreshness freshness;
    private final MaintenanceSettings settings;
    private final Supplier<UUID> ids;

    public MaintenanceService(FlightAggregationService aggregation, ProviderOfferRepository providerOffers,
                              FlightOfferRepository flightOffers, ProviderSnapshotRepository snapshots,
                              ProcessedEventRepository processedEvents, AggregationJobRepository jobs,
                              RatesVersionStore ratesVersions, ExchangeRates rates, UnitOfWork unitOfWork,
                              SearchCachePort cache, OfferChangeNotifier notifier, Clock clock,
                              QuoteFreshness freshness, MaintenanceSettings settings, Supplier<UUID> ids) {
        this.groups = new GroupReaggregator(aggregation, providerOffers, flightOffers, notifier);
        this.providerOffers = Objects.requireNonNull(providerOffers, "providerOffers");
        this.flightOffers = Objects.requireNonNull(flightOffers, "flightOffers");
        this.snapshots = Objects.requireNonNull(snapshots, "snapshots");
        this.processedEvents = Objects.requireNonNull(processedEvents, "processedEvents");
        this.jobs = Objects.requireNonNull(jobs, "jobs");
        this.ratesVersions = Objects.requireNonNull(ratesVersions, "ratesVersions");
        this.rates = Objects.requireNonNull(rates, "rates");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
        this.cache = Objects.requireNonNull(cache, "cache");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.freshness = Objects.requireNonNull(freshness, "freshness");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.ids = Objects.requireNonNull(ids, "ids");
    }

    @Override
    public MaintenanceResult expireStaleQuotes() {
        Instant cutoff = clock.instant().minus(freshness.maxAge());
        UUID run = ids.get();
        int affected = 0;
        int changes = 0;
        int pages = 0;
        while (pages < settings.maxPagesPerRun()) {
            List<ProviderOfferKey> candidates = providerOffers.findStaleKeys(cutoff, settings.pageSize());
            if (candidates.isEmpty()) {
                break;
            }
            Page page = unitOfWork.inTransaction(() -> {
                Set<OfferGroupKey> locked = new LinkedHashSet<>();
                groups.lockUntilStable(locked, candidates);
                List<ProviderOffer> expired = providerOffers.expireLocked(candidates, locked, cutoff);
                Set<OfferGroupKey> touched = groupsOf(expired);
                if (touched.isEmpty()) {
                    return new Page(0, GroupReaggregator.Changes.NONE);
                }
                return new Page(expired.size(), groups.write(touched, groups.aggregate(touched, List.of()), run, false));
            });
            pages++;
            affected += page.affected();
            changes += page.changes().list().size();
            evict(page.changes().routes());
            if (page.affected() == 0 || candidates.size() < settings.pageSize()) {
                break; // nothing deletable any more (all refreshed meanwhile), or last page
            }
        }
        return new MaintenanceResult(affected, changes, pages, false);
    }

    @Override
    public MaintenanceResult purgeDeparted() {
        Instant now = clock.instant();
        int affected = 0;
        int pages = 0;
        while (pages < settings.maxPagesPerRun()) {
            List<OfferGroupKey> departed = providerOffers.findDepartedGroupKeys(now, settings.pageSize());
            if (departed.isEmpty()) {
                break;
            }
            unitOfWork.inTransaction(() -> {
                Set<OfferGroupKey> locked = new LinkedHashSet<>(departed);
                groups.lockUntilStable(locked, List.of());
                providerOffers.deleteGroupsLocked(locked);
                flightOffers.deleteByIds(locked.stream().map(OfferGroupKey::offerId).toList());
                return null;
            });
            pages++;
            affected += departed.size();
            if (departed.size() < settings.pageSize()) {
                break;
            }
        }
        // No batch for a route older than yesterday (UTC) can be fresh any more.
        LocalDate before = LocalDate.ofInstant(now, ZoneOffset.UTC).minusDays(1);
        affected += drain(() -> snapshots.deleteRoutesBefore(before, settings.pageSize()));
        return new MaintenanceResult(affected, 0, pages, false);
    }

    @Override
    public MaintenanceResult repriceOutdatedGroups() {
        long configured = rates.version();
        long highest = ratesVersions.raiseTo(configured);
        if (highest > configured) {
            LOG.warning(() -> "rates version " + configured + " is older than the applied version " + highest
                    + "; this instance does not re-price (rolling deploy?)");
            return MaintenanceResult.skippedRun();
        }
        UUID run = ids.get();
        FlightOfferId after = null;
        int affected = 0;
        int changes = 0;
        int pages = 0;
        while (pages < settings.maxPagesPerRun()) {
            List<FlightOfferId> outdated = flightOffers.findIdsToReprice(configured, after, settings.pageSize());
            if (outdated.isEmpty()) {
                break;
            }
            after = outdated.getLast();
            GroupReaggregator.Changes page = unitOfWork.inTransaction(() -> {
                Set<OfferGroupKey> locked = new LinkedHashSet<>();
                flightOffers.findByIds(outdated).stream().map(FlightOffer::groupKey).forEach(locked::add);
                groups.lockUntilStable(locked, List.of());
                return groups.write(locked, groups.aggregate(locked, List.of()), run, true);
            });
            pages++;
            affected += outdated.size();
            changes += page.list().size();
            evict(page.routes());
            if (outdated.size() < settings.pageSize()) {
                break;
            }
        }
        return new MaintenanceResult(affected, changes, pages, false);
    }

    @Override
    public MaintenanceResult failAbandonedJobs() {
        Instant now = clock.instant();
        int failed = 0;
        for (AggregationJob job : jobs.findUnfinishedCreatedBefore(now.minus(settings.abandonedAfter()), settings.pageSize())) {
            if (jobs.saveIfUnfinished(job.fail("abandoned: no final state within " + settings.abandonedAfter(), now))) {
                failed++;
            }
        }
        return new MaintenanceResult(failed, 0, failed == 0 ? 0 : 1, false);
    }

    @Override
    public MaintenanceResult purgeHousekeeping() {
        Instant now = clock.instant();
        int deleted = drain(() -> processedEvents.deleteRecordedBefore(now.minus(settings.processedRetention()), settings.pageSize()));
        deleted += drain(() -> jobs.deleteFinishedBefore(now.minus(settings.jobRetention()), settings.pageSize()));
        return new MaintenanceResult(deleted, 0, 0, false);
    }

    /** Repeats a paged delete until a page is not full or the run's page budget is spent. */
    private int drain(Supplier<Integer> deletePage) {
        int total = 0;
        for (int page = 0; page < settings.maxPagesPerRun(); page++) {
            int deleted = deletePage.get();
            total += deleted;
            if (deleted < settings.pageSize()) {
                break;
            }
        }
        return total;
    }

    private static Set<OfferGroupKey> groupsOf(List<ProviderOffer> offers) {
        Set<OfferGroupKey> result = new LinkedHashSet<>();
        offers.forEach(o -> result.add(o.groupKey()));
        return result;
    }

    private void evict(Set<RouteKey> routes) {
        if (routes.isEmpty()) {
            return;
        }
        try {
            cache.evictRoutes(routes);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "could not evict search cache for " + routes + " (TTL bounds the impact)", e);
        }
    }

    private record Page(int affected, GroupReaggregator.Changes changes) {
    }
}
