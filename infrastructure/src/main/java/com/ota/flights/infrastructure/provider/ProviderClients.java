package com.ota.flights.infrastructure.provider;

import com.ota.flights.application.port.out.FlightProviderPort;
import com.ota.flights.application.port.out.ProviderQuery;
import com.ota.flights.domain.model.ProviderId;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.netty.channel.ChannelOption;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;
import org.springframework.web.util.UriBuilder;

import java.net.URI;
import java.util.function.Function;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Builds the three provider adapters of docs/providers/README.md from {@link ProviderProperties}. */
public final class ProviderClients {

    public static final ProviderId ALPHA = new ProviderId("mock-alpha");
    public static final ProviderId BETA = new ProviderId("mock-beta");
    public static final ProviderId GAMMA = new ProviderId("mock-gamma");
    /** Alpha and Beta answers are buffered whole; larger answers fail instead of exhausting memory. */
    static final int MAX_BODY_BYTES = 16 * 1024 * 1024;

    private ProviderClients() {
    }

    public static List<FlightProviderPort> create(WebClient.Builder builder, ProviderProperties p) {
        List<FlightProviderPort> providers = new ArrayList<>();
        if (enabled(p.alpha())) {
            providers.add(alpha(builder, p));
        }
        if (enabled(p.beta())) {
            providers.add(beta(builder, p));
        }
        if (enabled(p.gamma())) {
            providers.add(gamma(builder, p));
        }
        return providers;
    }

    public static HttpFlightProvider alpha(WebClient.Builder builder, ProviderProperties p) {
        AlphaJsonParser parser = new AlphaJsonParser(ALPHA);
        return provider(ALPHA, p.alpha(), builder, p,
                q -> b -> b.path("/alpha/flights").queryParam("from", q.origin().value())
                        .queryParam("to", q.destination().value()).queryParam("date", q.departureDate()).build(),
                (spec, q) -> spec.bodyToMono(String.class).defaultIfEmpty("").map(body -> parser.parse(body, q)));
    }

    public static HttpFlightProvider beta(WebClient.Builder builder, ProviderProperties p) {
        BetaXmlParser parser = new BetaXmlParser(BETA);
        return provider(BETA, p.beta(), builder, p,
                q -> b -> b.path("/beta/availability").queryParam("origin", q.origin().value())
                        .queryParam("destination", q.destination().value())
                        .queryParam("departureDate", q.departureDate()).build(),
                (spec, q) -> spec.bodyToMono(String.class).defaultIfEmpty("").map(body -> parser.parse(body, q)));
    }

    /**
     * Gamma is consumed as a line stream: no line is buffered beyond the codec limit, and the parsed answer is capped
     * at the same size as a buffered body ({@link GammaCsvParser#DEFAULT_MAX_BYTES}).
     */
    public static HttpFlightProvider gamma(WebClient.Builder builder, ProviderProperties p) {
        GammaCsvParser parser = new GammaCsvParser(GAMMA);
        return provider(GAMMA, p.gamma(), builder, p,
                q -> b -> b.path("/gamma/search").queryParam("o", q.origin().value())
                        .queryParam("d", q.destination().value()).queryParam("dt", q.departureDate()).build(),
                (spec, q) -> spec.bodyToFlux(String.class)
                        // a fresh parsing state per subscription, so a retry starts from scratch; an empty body
                        // yields the seed, whose finish() rejects the missing header
                        .reduceWith(() -> parser.stream(q), GammaCsvParser.Stream::accept)
                        .map(GammaCsvParser.Stream::finish));
    }

    private static HttpFlightProvider provider(ProviderId id, String baseUrl, WebClient.Builder builder,
                                               ProviderProperties p,
                                               Function<ProviderQuery, Function<UriBuilder, URI>> uri,
                                               HttpFlightProvider.ResponseReader reader) {
        HttpClient http = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) p.connectTimeout().toMillis())
                .responseTimeout(p.perAttemptTimeout());
        // Load event loops, native transport and resolver now: otherwise the first call after startup pays for it
        // and can exceed a short per-attempt timeout.
        http.warmup().block(Duration.ofSeconds(30));
        WebClient client = builder.clone().baseUrl(baseUrl)
                .clientConnector(new ReactorClientHttpConnector(http))
                .codecs(c -> c.defaultCodecs().maxInMemorySize(MAX_BODY_BYTES))
                .build();
        CircuitBreaker breaker = CircuitBreaker.of(id.value(), CircuitBreakerConfig.custom()
                .failureRateThreshold(p.failureRateThreshold())
                .slidingWindowSize(p.slidingWindowSize())
                .minimumNumberOfCalls(Math.min(p.slidingWindowSize(), 10))
                .waitDurationInOpenState(p.openStateWait())
                .permittedNumberOfCallsInHalfOpenState(2)
                .build());
        Bulkhead bulkhead = Bulkhead.of(id.value(), BulkheadConfig.custom()
                .maxConcurrentCalls(p.maxConcurrentCalls()).maxWaitDuration(Duration.ZERO).build());
        return new HttpFlightProvider(id, client, uri, reader, p, breaker, bulkhead);
    }

    private static boolean enabled(String url) {
        return url != null && !url.isBlank();
    }
}
