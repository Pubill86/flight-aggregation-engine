package com.ota.flights.domain.pricing;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Freezes whatever a source {@link ExchangeRates} answers the first time each pair is asked, so one
 * aggregation run sees one consistent set of rates even if the source is refreshed meanwhile
 * (ADR-0003 §7). Not thread-safe: create one per run.
 */
public final class RatesSnapshot implements ExchangeRates {

    private final ExchangeRates source;
    private final Map<String, Optional<BigDecimal>> frozen = new HashMap<>();
    private final long version;

    private RatesSnapshot(ExchangeRates source) {
        this.source = Objects.requireNonNull(source, "source");
        this.version = source.version();
    }

    public static RatesSnapshot of(ExchangeRates source) {
        return source instanceof RatesSnapshot snapshot ? snapshot : new RatesSnapshot(source);
    }

    /** The version of the source when the snapshot was taken; it never changes during the run. */
    @Override
    public long version() {
        return version;
    }

    @Override
    public Optional<BigDecimal> rate(Currency from, Currency to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        return frozen.computeIfAbsent(from.getCurrencyCode() + '>' + to.getCurrencyCode(),
                key -> Objects.requireNonNull(source.rate(from, to), "ExchangeRates must not return null"));
    }
}
