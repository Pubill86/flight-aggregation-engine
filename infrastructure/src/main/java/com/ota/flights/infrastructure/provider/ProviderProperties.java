package com.ota.flights.infrastructure.provider;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Provider clients (ADR-0007 time budget). Startup fails unless every attempt fits the fan-out deadline:
 * {@code perAttemptTimeout × maxAttempts + retryBackoff × (maxAttempts − 1) ≤ deadline}, so a retry is never
 * started that could not finish before the job gives up on the provider.
 *
 * @param deadline                  the fan-out deadline: the job stops waiting for providers after it
 * @param perAttemptTimeout         one HTTP attempt, connect to last byte
 * @param maxAttempts               attempts per call, the first included (retries: 5xx, timeouts, I/O errors)
 * @param retryBackoff              pause between attempts
 * @param connectTimeout            TCP connect timeout
 * @param maxConcurrentCalls        bulkhead per provider
 * @param failureRateThreshold      circuit breaker: percentage of failed calls that opens it
 * @param slidingWindowSize         circuit breaker: calls considered
 * @param openStateWait             circuit breaker: time open before probing again
 * @param alpha                     Mock-Alpha base URL ({@code null} or blank: provider disabled)
 * @param beta                      Mock-Beta base URL
 * @param gamma                     Mock-Gamma base URL
 */
@ConfigurationProperties("flights.providers")
public record ProviderProperties(Duration deadline, Duration perAttemptTimeout, Integer maxAttempts, Duration retryBackoff,
                                 Duration connectTimeout, Integer maxConcurrentCalls, Float failureRateThreshold,
                                 Integer slidingWindowSize, Duration openStateWait,
                                 String alpha, String beta, String gamma) {

    public ProviderProperties {
        deadline = deadline == null ? Duration.ofSeconds(12) : deadline;
        // 5.5 s: the slowest documented answer (5000 ms) plus overhead; 5.5 s × 2 + 0.5 s = 11.5 s ≤ 12 s (ADR-0007)
        perAttemptTimeout = perAttemptTimeout == null ? Duration.ofMillis(5500) : perAttemptTimeout;
        maxAttempts = maxAttempts == null ? 2 : maxAttempts;
        retryBackoff = retryBackoff == null ? Duration.ofMillis(500) : retryBackoff;
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(1) : connectTimeout;
        maxConcurrentCalls = maxConcurrentCalls == null ? 100 : maxConcurrentCalls;
        failureRateThreshold = failureRateThreshold == null ? 50f : failureRateThreshold;
        slidingWindowSize = slidingWindowSize == null ? 20 : slidingWindowSize;
        openStateWait = openStateWait == null ? Duration.ofSeconds(30) : openStateWait;
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be >= 1");
        }
        if (!perAttemptTimeout.isPositive() || retryBackoff.isNegative() || !deadline.isPositive()) {
            throw new IllegalArgumentException("timeouts must be positive");
        }
        if (connectTimeout.compareTo(perAttemptTimeout) > 0) {
            throw new IllegalArgumentException("connectTimeout must not exceed perAttemptTimeout");
        }
        if (worstCase(perAttemptTimeout, maxAttempts, retryBackoff).compareTo(deadline) > 0) {
            throw new IllegalArgumentException("provider time budget exceeds the fan-out deadline: " + perAttemptTimeout
                    + " x " + maxAttempts + " attempts + backoff " + retryBackoff + " = "
                    + worstCase(perAttemptTimeout, maxAttempts, retryBackoff) + " > " + deadline);
        }
    }

    /** The longest a call can take before it fails on its own. */
    public Duration worstCaseCallDuration() {
        return worstCase(perAttemptTimeout, maxAttempts, retryBackoff);
    }

    private static Duration worstCase(Duration perAttempt, int attempts, Duration backoff) {
        return perAttempt.multipliedBy(attempts).plus(backoff.multipliedBy(attempts - 1L));
    }
}
