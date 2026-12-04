package com.ota.flights.application.port.out;

import java.util.function.Supplier;

/**
 * Runs work atomically (a database transaction): all writes commit, or none do.
 * <p>
 * Isolation: <strong>READ COMMITTED</strong> (ADR-0007). Each statement must see data committed before it
 * started, so reads issued after {@link ProviderOfferRepository#lockGroups} observe the commit of the previous
 * lock holder. Under REPEATABLE READ/SERIALIZABLE the snapshot is taken at the first statement (the lock
 * call itself) and the group locks would not prevent lost updates.
 */
public interface UnitOfWork {

    <T> T inTransaction(Supplier<T> work);
}
