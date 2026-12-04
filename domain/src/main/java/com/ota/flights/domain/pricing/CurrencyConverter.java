package com.ota.flights.domain.pricing;

import com.ota.flights.domain.model.Money;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Objects;

/** Converts money at full precision; rounding is done once, by {@link PricingService} (ADR-0003). */
public final class CurrencyConverter {

    private final ExchangeRates exchangeRates;

    public CurrencyConverter(ExchangeRates exchangeRates) {
        this.exchangeRates = Objects.requireNonNull(exchangeRates, "exchangeRates");
    }

    public Money convert(Money money, Currency target) {
        Objects.requireNonNull(money, "money");
        Objects.requireNonNull(target, "target");
        if (money.currency().equals(target)) {
            return money;
        }
        BigDecimal rate = exchangeRates.rate(money.currency(), target)
                .orElseThrow(() -> new UnsupportedCurrencyException(money.currency(), target));
        if (rate.signum() <= 0) {
            throw new IllegalStateException("Exchange rate " + money.currency() + "->" + target
                    + " must be positive but was " + rate);
        }
        return new Money(money.amount().multiply(rate), target);
    }

    public boolean supports(Currency from, Currency to) {
        return exchangeRates.rate(from, to).isPresent();
    }
}
