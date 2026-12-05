package com.ota.flights.application.fakes;

import com.ota.flights.application.port.out.RatesVersionStore;

public final class InMemoryRatesVersions implements RatesVersionStore {

    public long highest;

    @Override
    public long raiseTo(long version) {
        highest = Math.max(highest, version);
        return highest;
    }
}
