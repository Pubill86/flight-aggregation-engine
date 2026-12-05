package com.ota.flights.application.cursor;

/** The cursor is malformed, forged, from another version, or was issued for other filters (HTTP 400). */
public final class InvalidCursorException extends RuntimeException {

    public InvalidCursorException(String message) {
        super(message);
    }
}
