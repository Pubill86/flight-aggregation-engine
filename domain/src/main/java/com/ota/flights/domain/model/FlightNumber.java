package com.ota.flights.domain.model;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Flight number without the carrier prefix: 1-4 digits plus an optional operational suffix letter.
 * Normalized without leading zeros so that "0123" and "123" from different providers are equal (ADR-0002).
 */
public record FlightNumber(String value) {

    private static final Pattern FORMAT = Pattern.compile("(\\d{1,4})([A-Z]?)");

    public FlightNumber {
        Objects.requireNonNull(value, "flight number");
        String raw = value.strip().toUpperCase(Locale.ROOT);
        Matcher m = FORMAT.matcher(raw);
        if (!m.matches()) {
            throw new IllegalArgumentException("Invalid flight number: '" + raw + "'");
        }
        int number = Integer.parseInt(m.group(1));
        if (number == 0) {
            throw new IllegalArgumentException("Flight number cannot be zero: '" + raw + "'");
        }
        value = number + m.group(2);
    }

    @Override
    public String toString() {
        return value;
    }
}
