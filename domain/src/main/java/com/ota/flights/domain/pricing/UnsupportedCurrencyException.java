package com.ota.flights.domain.pricing;

import java.util.Currency;

/** Thrown when pricing is asked to convert a currency without a rate. Validation should prevent it. */
public final class UnsupportedCurrencyException extends RuntimeException {

    public UnsupportedCurrencyException(Currency from, Currency to) {
        super("No exchange rate from " + from + " to " + to);
    }
}
