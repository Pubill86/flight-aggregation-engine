package com.ota.flights.domain.model;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** Identity of a GDS provider (e.g. {@code mock-alpha}). Lower-case slug. */
public record ProviderId(String value) implements Comparable<ProviderId> {

    private static final Pattern SLUG = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");

    public ProviderId {
        Objects.requireNonNull(value, "provider id");
        value = value.strip().toLowerCase(Locale.ROOT);
        if (!SLUG.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid provider id: '" + value + "'");
        }
    }

    @Override
    public int compareTo(ProviderId other) {
        return value.compareTo(other.value);
    }

    @Override
    public String toString() {
        return value;
    }
}
