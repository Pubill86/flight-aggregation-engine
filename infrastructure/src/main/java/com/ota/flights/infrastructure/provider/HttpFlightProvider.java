package com.ota.flights.infrastructure.provider;

import com.ota.flights.application.port.out.FlightProviderPort;
import com.ota.flights.application.port.out.ProviderQuery;
import com.ota.flights.application.port.out.ProviderResponse;
import com.ota.flights.domain.model.ProviderId;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.reactor.bulkhead.operator.BulkheadOperator;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.util.UriBuilder;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

import java.net.URI;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * One provider over HTTP (ADR-0007): each attempt is bounded by {@code perAttemptTimeout}; 5xx answers, timeouts
 * and I/O errors are retried up to {@code maxAttempts} with a fixed pause; 4xx answers and unusable bodies are not.
 * A circuit breaker fails fast while the provider keeps failing, and a bulkhead bounds concurrent calls.
 * <p>
 * Cancelling the returned future (the fan-out does so at its deadline) disposes the subscription, which aborts the
 * HTTP exchange and closes its connection: no work continues for an answer nobody waits for.
 */
public class HttpFlightProvider implements FlightProviderPort {

    /** Reads one response into offers, e.g. a buffered document or a line stream. */
    @FunctionalInterface
    public interface ResponseReader extends BiFunction<WebClient.ResponseSpec, ProviderQuery, Mono<ProviderResponse>> {
    }

    private final ProviderId id;
    private final WebClient client;
    private final Function<ProviderQuery, Function<UriBuilder, URI>> uri;
    private final ResponseReader reader;
    private final ProviderProperties settings;
    private final CircuitBreaker circuitBreaker;
    private final Bulkhead bulkhead;
    private final LongAdder retries = new LongAdder();

    public HttpFlightProvider(ProviderId id, WebClient client, Function<ProviderQuery, Function<UriBuilder, URI>> uri,
                              ResponseReader reader, ProviderProperties settings, CircuitBreaker circuitBreaker,
                              Bulkhead bulkhead) {
        this.id = Objects.requireNonNull(id, "id");
        this.client = Objects.requireNonNull(client, "client");
        this.uri = Objects.requireNonNull(uri, "uri");
        this.reader = Objects.requireNonNull(reader, "reader");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.circuitBreaker = Objects.requireNonNull(circuitBreaker, "circuitBreaker");
        this.bulkhead = Objects.requireNonNull(bulkhead, "bulkhead");
    }

    @Override
    public ProviderId id() {
        return id;
    }

    /** The provider's circuit breaker, read by the provider health endpoint (ADR-0008). */
    public CircuitBreaker circuitBreaker() {
        return circuitBreaker;
    }

    /** The provider's bulkhead, exposed as metrics. */
    public Bulkhead bulkhead() {
        return bulkhead;
    }

    /** Retries since startup (attempts after the first of a call), exposed as a metric. */
    public long retryCount() {
        return retries.sum();
    }

    @Override
    public CompletableFuture<ProviderResponse> search(ProviderQuery query) {
        Objects.requireNonNull(query, "query");
        Mono<ProviderResponse> attempt = Mono.defer(() -> reader.apply(
                        client.get().uri(uri.apply(query)).retrieve()
                                .onStatus(HttpStatusCode::is4xxClientError, r -> r.createException().map(e ->
                                        new ProviderProtocolException(id + " rejected the request: " + e.getStatusCode(), e))),
                        query))
                .timeout(settings.perAttemptTimeout());
        Mono<ProviderResponse> call = attempt
                .retryWhen(Retry.fixedDelay(settings.maxAttempts() - 1L, settings.retryBackoff())
                        .filter(HttpFlightProvider::retryable)
                        .doBeforeRetry(signal -> retries.increment())
                        .onRetryExhaustedThrow((spec, signal) -> signal.failure()))
                .transformDeferred(CircuitBreakerOperator.of(circuitBreaker))
                .transformDeferred(BulkheadOperator.of(bulkhead));

        CompletableFuture<ProviderResponse> future = new CompletableFuture<>();
        Disposable subscription = call.subscribe(future::complete, future::completeExceptionally);
        future.whenComplete((response, failure) -> {
            if (future.isCancelled()) {
                subscription.dispose();
            }
        });
        return future;
    }

    static boolean retryable(Throwable failure) {
        return failure instanceof TimeoutException
                || failure instanceof WebClientRequestException
                || failure instanceof WebClientResponseException e && e.getStatusCode().is5xxServerError();
    }
}
