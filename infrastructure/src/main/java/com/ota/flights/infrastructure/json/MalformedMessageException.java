package com.ota.flights.infrastructure.json;

/** A stored or transported document that is not valid JSON of a known schema. Never retryable (ADR-0005). */
public class MalformedMessageException extends RuntimeException {

    public MalformedMessageException(String message) {
        super(message);
    }

    public MalformedMessageException(String message, Throwable cause) {
        super(message, cause);
    }
}
