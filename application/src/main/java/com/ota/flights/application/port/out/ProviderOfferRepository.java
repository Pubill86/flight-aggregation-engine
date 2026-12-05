package com.ota.flights.application.port.out;

import com.ota.flights.domain.model.OfferGroupKey;
import com.ota.flights.domain.model.ProviderOffer;

import java.util.Collection;
import java.util.List;

/** Every provider's latest quote, the state from which the cheapest offer of a group is recomputed. */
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

    /** Insert or replace by {@link ProviderOfferKey} (the quote may have moved to another group). */
    void upsertAll(Collection<ProviderOffer> offers);

    void deleteByKeys(Collection<ProviderOfferKey> keys);
}
