package com.ota.flights.infrastructure.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * HTTP and SSE settings ({@code flights.web.*}, ADR-0008).
 *
 * @param allowedOrigins   browser origins allowed by CORS (the dashboard); empty allows none
 * @param sseTimeout       a stream is closed after this long; the client reconnects and re-queries
 * @param heartbeat        interval of the {@code :} comment that keeps proxies from closing idle streams
 * @param jobPollInterval  how often open job streams re-read the job, so a job run by another instance still
 *                         reaches its final state
 * @param maxStreams       open streams per instance; further requests get 503
 * @param streamBuffer     events queued per stream; a client that falls this far behind is disconnected
 * @param retry            reconnection delay sent to clients in the SSE {@code retry} field
 * @param adminEnabled     exposes the dead-letter replay endpoint; off by default because it has no authentication
 */
@ConfigurationProperties("flights.web")
public record WebProperties(List<String> allowedOrigins, Duration sseTimeout, Duration heartbeat,
                            Duration jobPollInterval, Integer maxStreams, Integer streamBuffer, Duration retry,
                            Boolean adminEnabled) {

    public WebProperties {
        allowedOrigins = allowedOrigins == null ? List.of()
                : allowedOrigins.stream().filter(origin -> !origin.isBlank()).toList();
        sseTimeout = sseTimeout == null ? Duration.ofMinutes(30) : sseTimeout;
        heartbeat = heartbeat == null ? Duration.ofSeconds(15) : heartbeat;
        jobPollInterval = jobPollInterval == null ? Duration.ofSeconds(2) : jobPollInterval;
        maxStreams = maxStreams == null ? 1_000 : maxStreams;
        streamBuffer = streamBuffer == null ? 100 : streamBuffer;
        retry = retry == null ? Duration.ofSeconds(3) : retry;
        adminEnabled = adminEnabled != null && adminEnabled;
        if (maxStreams < 1 || streamBuffer < 1) {
            throw new IllegalArgumentException("maxStreams and streamBuffer must be positive");
        }
    }

    public static WebProperties defaults() {
        return new WebProperties(null, null, null, null, null, null, null, null);
    }
}
