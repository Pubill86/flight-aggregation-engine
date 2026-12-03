package com.ota.flights.domain.pricing;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Optional;

/**
 * Domain port for currency conversion rates (ADR-0003). Implementations must return
 * {@code 1} for {@code from == to} and empty for unsupported pairs. Must not perform blocking I/O
 * on the call path.
 * <p>
 * <b>Snapshot contract:</b> an instance must be immutable for the whole of one aggregation run
 * (validation, selection and pricing read it several times). Infrastructure refreshes rates by
 * building a new snapshot (e.g. {@link FixedExchangeRates}) per run, never by mutating one in place.
 */
@FunctionalInterface
public interface ExchangeRates {

    Optional<BigDecimal> rate(Currency from, Currency to);
}
