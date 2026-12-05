package com.ota.flights.application.port.out;

/**
 * The highest exchange-rates version any instance has applied (ADR-0005 rev 3, issue 3). Versions only grow,
 * so an instance still configured with older rates (rolling deploy) never re-prices backwards.
 */
public interface RatesVersionStore {

    /**
     * Atomically raises the stored version to {@code version} if it is higher.
     *
     * @return the stored version afterwards (greater than {@code version} if a newer instance already ran)
     */
    long raiseTo(long version);
}
