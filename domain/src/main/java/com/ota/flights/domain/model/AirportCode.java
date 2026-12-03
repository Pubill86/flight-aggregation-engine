package com.ota.flights.domain.model;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** IATA airport code: exactly three letters, stored upper-case. */
public record AirportCode(String value) {

    private static final Pattern IATA = Pattern.compile("[A-Z]{3}");

    public AirportCode {
        Objects.requireNonNull(value, "airport code");
        value = value.strip().toUpperCase(Locale.ROOT);
        if (!IATA.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid IATA airport code: '" + value + "'");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
