package com.ota.flights.application.port.out;

import com.ota.flights.domain.model.OfferGroupKey;
import com.ota.flights.domain.model.ProviderId;
import com.ota.flights.domain.model.ProviderOffer;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Every provider's latest quote, the state from which the cheapest offer of a group is recomputed.
 * <p>
 * <strong>Write invariant</strong> (ADR-0005 rev 3): a row is inserted, updated, moved or deleted only by a
 * transaction that holds the lock ({@link #lockGroups}) of the group it is in, before and after the change.
 */
public interface ProviderOfferRepository {

    /**
     * Serializes concurrent re-aggregation of the same groups (ADR-0007 "Concurrent ingestion"). Must be called
     * inside a {@link UnitOfWork}; blocks until this transaction holds an exclusive lock on every given group,
     * and keeps them until commit or rollback. Locks are re-entrant within a transaction. Implementations acquire
     * them in a deterministic order (e.g. PostgreSQL {@code pg_advisory_xact_lock} sorted by lock id) so that two
     * callers locking overlapping sets in one call cannot deadlock; a deadlock the database still detects
     * surfaces as an exception and rolls the transaction back (the event is then redelivered). Waiting is bounded
     * (e.g. {@code SET LOCAL lock_timeout}): a lock not obtained in time also throws, with the same outcome.
     */
    void lockGroups(Collection<OfferGroupKey> groupKeys);

    List<ProviderOffer> findByGroupKeys(Collection<OfferGroupKey> groupKeys);

    List<ProviderOffer> findByKeys(Collection<ProviderOfferKey> keys);

    /** The {@code fetchedAt} of the stored quotes among {@code keys} (absent keys are not in the map). */
    Map<ProviderOfferKey, Instant> fetchedAtOf(Collection<ProviderOfferKey> keys);

    /** Keys of {@code provider}'s stored quotes on {@code route} fetched before {@code olderThan}: withdrawal candidates. */
    List<ProviderOfferKey> findKeysByProviderAndRoute(ProviderId provider, RouteKey route, Instant olderThan);

    /**
     * Insert or replace by {@link ProviderOfferKey} (the quote may have moved to another group), recording
     * {@code fetchedAt} as the quote's version. Callers have already dropped quotes whose stored version is newer.
     */
    void upsertAll(Collection<ProviderOffer> offers, Instant fetchedAt);

    /** Deletes by key; callers hold the locks of the rows' groups. */
    void deleteByKeys(Collection<ProviderOfferKey> keys);

    /**
     * Withdraws, with the full predicate, the quotes among {@code keys} that are still {@code provider}'s, on
     * {@code route}, in one of {@code lockedGroups} and fetched before {@code olderThan}. Candidates that left
     * that scope meanwhile are not touched.
     *
     * @return the rows actually deleted (their groups must be re-aggregated)
     */
    List<ProviderOffer> withdrawLocked(ProviderId provider, RouteKey route, Collection<ProviderOfferKey> keys,
                                       Collection<OfferGroupKey> lockedGroups, Instant olderThan);

    /** Keys of quotes fetched before {@code olderThan} (expiry candidates), at most {@code limit}. */
    List<ProviderOfferKey> findStaleKeys(Instant olderThan, int limit);

    /**
     * Expires, with the full predicate, the quotes among {@code keys} that are in one of {@code lockedGroups} and
     * still fetched before {@code olderThan} (a quote refreshed meanwhile is kept).
     *
     * @return the rows actually deleted
     */
    List<ProviderOffer> expireLocked(Collection<ProviderOfferKey> keys, Collection<OfferGroupKey> lockedGroups, Instant olderThan);

    /** Groups whose itinerary departed before {@code before}, at most {@code limit}. */
    List<OfferGroupKey> findDepartedGroupKeys(Instant before, int limit);

    /** Deletes every quote of the given (locked) groups. */
    void deleteGroupsLocked(Collection<OfferGroupKey> lockedGroups);
}
