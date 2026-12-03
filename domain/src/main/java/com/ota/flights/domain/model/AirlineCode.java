package com.ota.flights.domain.model;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** IATA airline designator: two alphanumerics with at least one letter (e.g. IB, U2, 3K). */
public record AirlineCode(String value) {

    private static final Pattern IATA = Pattern.compile("(?=.*[A-Z])[A-Z0-9]{2}");

    public AirlineCode {
        Objects.requireNonNull(value, "airline code");
        value = value.strip().toUpperCase(Locale.ROOT);
        if (!IATA.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid IATA airline code: '" + value + "'");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
