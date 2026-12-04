package com.ota.flights.application.port.in;

import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** A client request that violates input rules. Carries every field error (field -> message); maps to HTTP 400. */
public final class InvalidRequestException extends RuntimeException {

    private final Map<String, String> fieldErrors;

    public InvalidRequestException(Map<String, String> fieldErrors) {
        super("Invalid request: " + new TreeMap<>(Objects.requireNonNull(fieldErrors, "fieldErrors")));
        if (fieldErrors.isEmpty()) {
            throw new IllegalArgumentException("at least one field error is required");
        }
        this.fieldErrors = Map.copyOf(fieldErrors);
    }

    public Map<String, String> fieldErrors() {
        return fieldErrors;
    }
}
