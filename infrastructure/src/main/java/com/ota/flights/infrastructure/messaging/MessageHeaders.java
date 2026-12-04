package com.ota.flights.infrastructure.messaging;

/** Headers on pipeline records; copied to dead letters, so an operator can find a batch without decoding it. */
public final class MessageHeaders {

    public static final String EVENT_ID = "x-event-id";
    public static final String PROVIDER = "x-provider";
    public static final String CORRELATION_ID = "x-correlation-id";
    public static final String CHANGE_ID = "x-change-id";
    public static final String SCHEMA_VERSION = "x-schema-version";
    public static final String FAILURE_CLASS = "x-failure-class";
    /** Deliveries of a dead letter before it was dead-lettered. */
    public static final String DELIVERY_ATTEMPTS = "x-delivery-attempts";

    private MessageHeaders() {
    }
}
