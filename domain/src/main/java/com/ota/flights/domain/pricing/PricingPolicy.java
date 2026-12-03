package com.ota.flights.domain.pricing;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Objects;

/**
 * OTA pricing configuration (ADR-0003).
 *
 * @param sellingCurrency currency every final price is expressed in
 * @param markupRate      operational markup as a fraction, in [0, 1); default 0.05 (5%)
 */
public record PricingPolicy(Currency sellingCurrency, BigDecimal markupRate) {

    public static final BigDecimal DEFAULT_MARKUP_RATE = new BigDecimal("0.05");

    public PricingPolicy {
        Objects.requireNonNull(sellingCurrency, "sellingCurrency");
        Objects.requireNonNull(markupRate, "markupRate");
        if (markupRate.signum() < 0 || markupRate.compareTo(BigDecimal.ONE) >= 0) {
            throw new IllegalArgumentException("markupRate must be within [0, 1): " + markupRate);
        }
    }

    public static PricingPolicy defaults(Currency sellingCurrency) {
        return new PricingPolicy(sellingCurrency, DEFAULT_MARKUP_RATE);
    }

    BigDecimal markupFactor() {
        return BigDecimal.ONE.add(markupRate);
    }
}
