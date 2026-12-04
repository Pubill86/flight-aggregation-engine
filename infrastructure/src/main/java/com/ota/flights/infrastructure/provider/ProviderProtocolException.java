package com.ota.flights.infrastructure.provider;

/**
 * The provider's answer as a whole is unusable (not JSON/XML/CSV of the documented shape), or it rejected the
 * request (HTTP 4xx). Not retried: the same request would fail the same way.
 */
public class ProviderProtocolException extends RuntimeException {

    public ProviderProtocolException(String message) {
        super(message);
    }

    public ProviderProtocolException(String message, Throwable cause) {
        super(message, cause);
    }
}
