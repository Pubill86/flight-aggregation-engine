package com.ota.flights.infrastructure.observability;

import org.slf4j.MDC;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * Keys of the logging context (MDC) and its propagation to worker threads. Structured logs (ECS) carry them as
 * fields; the plain-text pattern prints the correlation id and the provider.
 */
public final class LogContext {

    public static final String CORRELATION_ID = "correlationId";
    public static final String PROVIDER = "provider";
    public static final String EVENT_ID = "eventId";

    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9._:-]{1,64}");

    private LogContext() {
    }

    /** Returns whether a client-supplied id can be logged as is: bounded length, no spaces or line breaks. */
    public static boolean isSafeId(String id) {
        return id != null && SAFE_ID.matcher(id).matches();
    }

    /** Runs {@code task} with the logging context of the calling thread, then restores the worker's own. */
    public static Runnable propagate(Runnable task) {
        Map<String, String> captured = MDC.getCopyOfContextMap();
        return () -> {
            Map<String, String> previous = MDC.getCopyOfContextMap();
            set(captured);
            try {
                task.run();
            } finally {
                set(previous);
            }
        };
    }

    private static void set(Map<String, String> context) {
        if (context == null) {
            MDC.clear();
        } else {
            MDC.setContextMap(context);
        }
    }
}
