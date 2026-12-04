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

    /**
     * Monotonic version of this set of rates (ADR-0005 rev 3, issue 3): increased with every rates change and
     * stored with each priced offer, so outdated rows can be re-priced. {@code 0} means "unversioned".
     */
    default long version() {
        return 0;
    }
}
