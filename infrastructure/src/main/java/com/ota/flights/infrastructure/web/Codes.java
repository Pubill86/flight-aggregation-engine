package com.ota.flights.infrastructure.web;

import com.ota.flights.domain.model.AirportCode;

import java.util.Map;

/** Parses request codes into domain value objects, collecting field errors instead of throwing. */
final class Codes {

    private Codes() {
    }

    /** @return the code, or {@code null} when absent or invalid (then {@code errors} gets an entry) */
    static AirportCode airport(String field, String text, Map<String, String> errors) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return new AirportCode(text.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            errors.put(field, "must be a 3-letter IATA airport code");
            return null;
        }
    }
}
