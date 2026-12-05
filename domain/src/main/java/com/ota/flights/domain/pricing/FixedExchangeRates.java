package com.ota.flights.domain.pricing;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Immutable snapshot of rates into a single target currency. */
public final class FixedExchangeRates implements ExchangeRates {

    private final Currency target;
    private final Map<Currency, BigDecimal> ratesToTarget;
    private final long version;

    public FixedExchangeRates(Currency target, Map<Currency, BigDecimal> ratesToTarget) {
        this(target, ratesToTarget, 0);
    }

    /** @param version monotonic rates version, {@code >= 0} (ADR-0005 rev 3) */
    public FixedExchangeRates(Currency target, Map<Currency, BigDecimal> ratesToTarget, long version) {
        if (version < 0) {
            throw new IllegalArgumentException("version must not be negative: " + version);
        }
        this.version = version;
        this.target = Objects.requireNonNull(target, "target");
        this.ratesToTarget = Map.copyOf(Objects.requireNonNull(ratesToTarget, "ratesToTarget"));
        this.ratesToTarget.forEach((currency, rate) -> {
            if (rate.signum() <= 0) {
                throw new IllegalArgumentException("Rate for " + currency + " must be positive: " + rate);
            }
        });
    }

    @Override
    public long version() {
        return version;
    }

    @Override
    public Optional<BigDecimal> rate(Currency from, Currency to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (from.equals(to)) {
            return Optional.of(BigDecimal.ONE);
        }
        if (!to.equals(target)) {
            return Optional.empty();
        }
        return Optional.ofNullable(ratesToTarget.get(from));
    }
}
