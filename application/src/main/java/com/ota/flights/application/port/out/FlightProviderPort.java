package com.ota.flights.application.port.out;

import com.ota.flights.domain.model.ProviderId;

import java.util.concurrent.CompletableFuture;

/**
 * Driven port to one GDS provider. Implementations (WebClient adapters) are non-blocking, apply their own
 * timeout/retry/circuit-breaker/bulkhead policies, never apply markup, and complete the future
 * exceptionally on provider failure. They should not throw synchronously; the caller tolerates it anyway.
 * <p>
 * Cancellation: the caller cancels the returned future when the overall deadline expires. Adapters must
 * propagate that cancellation to the underlying request (e.g. Reactor {@code Mono#toFuture}, which disposes
 * the subscription), so a timed-out call does not keep a connection busy.
 * <p>
 * Time budget (ADR-0007): per-attempt timeout x attempts + backoff must fit inside the fan-out deadline.
 */
public interface FlightProviderPort {

    ProviderId id();

    CompletableFuture<ProviderResponse> search(ProviderQuery query);
}
