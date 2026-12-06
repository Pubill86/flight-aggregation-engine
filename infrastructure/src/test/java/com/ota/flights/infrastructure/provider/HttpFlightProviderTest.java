package com.ota.flights.infrastructure.provider;

import com.ota.flights.application.port.out.ProviderResponse;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.ota.flights.infrastructure.provider.ProviderPayloads.MAD_JFK;
import static com.ota.flights.infrastructure.provider.StubProviderServer.delay;
import static com.ota.flights.infrastructure.provider.StubProviderServer.ok;
import static com.ota.flights.infrastructure.provider.StubProviderServer.slowStream;
import static com.ota.flights.infrastructure.provider.StubProviderServer.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Adapter behaviour over real HTTP (Phase 3 entry criterion 4), against an in-JVM scripted server. */
@DisplayName("Provider HTTP adapters")
class HttpFlightProviderTest {

    private final StubProviderServer server = startServer();

    private static StubProviderServer startServer() {
        try {
            return new StubProviderServer();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private ProviderProperties settings(Duration perAttempt, int attempts) {
        return new ProviderProperties(Duration.ofSeconds(12), perAttempt, attempts, Duration.ofMillis(50),
                Duration.ofMillis(200), 10, 50f, 4, Duration.ofMinutes(1), server.url(), server.url(), server.url());
    }

    private ProviderProperties settings() {
        return settings(Duration.ofSeconds(2), 2);
    }

    private static ProviderResponse await(CompletableFuture<ProviderResponse> call) throws Exception {
        return call.get(20, TimeUnit.SECONDS);
    }

    @Nested
    @DisplayName("answers")
    class Answers {

        @Test
        @DisplayName("each provider's documented format is read over HTTP, malformed records counted")
        void formats() throws Exception {
            server.then(ok("application/json", ProviderPayloads.ALPHA))
                    .then(ok("application/xml", ProviderPayloads.BETA))
                    .then(ok("text/csv", ProviderPayloads.GAMMA));

            ProviderResponse alpha = await(ProviderClients.alpha(WebClient.builder(), settings()).search(MAD_JFK));
            ProviderResponse beta = await(ProviderClients.beta(WebClient.builder(), settings()).search(MAD_JFK));
            ProviderResponse gamma = await(ProviderClients.gamma(WebClient.builder(), settings()).search(MAD_JFK));

            assertThat(alpha.offers()).hasSize(2);
            assertThat(alpha.malformedRecords()).isEqualTo(3);
            assertThat(beta.offers()).hasSize(1);
            assertThat(beta.malformedRecords()).isEqualTo(1);
            assertThat(gamma.offers()).hasSize(2);
            assertThat(gamma.malformedRecords()).isEqualTo(2);
        }

        @Test
        @DisplayName("an HTTP 500 is retried and the second attempt's answer is used")
        void retries5xx() throws Exception {
            server.then(status(500)).then(ok("application/json", ProviderPayloads.ALPHA));

            HttpFlightProvider alpha = ProviderClients.alpha(WebClient.builder(), settings());
            ProviderResponse response = await(alpha.search(MAD_JFK));

            assertThat(response.offers()).hasSize(2);
            assertThat(server.requests).hasValue(2);
            assertThat(alpha.retryCount()).as("retries are counted for metrics").isEqualTo(1);
        }

        @Test
        @DisplayName("an HTTP 400 is not retried")
        void noRetryOn4xx() {
            server.then(status(400));
            HttpFlightProvider alpha = ProviderClients.alpha(WebClient.builder(), settings());

            assertThatThrownBy(() -> await(alpha.search(MAD_JFK)))
                    .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(ProviderProtocolException.class);
            assertThat(server.requests).hasValue(1);
            assertThat(alpha.retryCount()).isZero();
        }

        @Test
        @DisplayName("an unusable body is not retried")
        void noRetryOnGarbage() {
            server.then(ok("application/json", "{not json"));

            assertThatThrownBy(() -> await(ProviderClients.alpha(WebClient.builder(), settings()).search(MAD_JFK)))
                    .hasCauseInstanceOf(ProviderProtocolException.class);
            assertThat(server.requests).hasValue(1);
        }

        @Test
        @DisplayName("persistent 500s fail after maxAttempts")
        void exhausted() {
            server.then(status(503));

            assertThatThrownBy(() -> await(ProviderClients.beta(WebClient.builder(), settings(Duration.ofSeconds(2), 3))
                    .search(MAD_JFK))).isInstanceOf(ExecutionException.class);
            assertThat(server.requests).hasValue(3);
        }
    }

    @Nested
    @DisplayName("time budget")
    class TimeBudget {

        @Test
        @DisplayName("each attempt is cut at perAttemptTimeout, the retry reaches the server, and the call fails within the worst case")
        void perAttemptTimeout() throws Exception {
            server.then(ok("application/json", "[]")).then(delay(5_000, ok("application/json", "[]")));
            // the first exchange of a fresh JVM loads classes for longer than 300 ms: warm up with a patient client
            await(ProviderClients.alpha(WebClient.builder(), settings()).search(MAD_JFK));
            ProviderProperties p = settings(Duration.ofMillis(300), 2);
            HttpFlightProvider alpha = ProviderClients.alpha(WebClient.builder(), p);
            long start = System.nanoTime();

            assertThatThrownBy(() -> await(alpha.search(MAD_JFK))).hasCauseInstanceOf(TimeoutException.class);

            Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
            assertThat(server.requests).as("warm-up + both attempts reached the server").hasValue(3);
            assertThat(elapsed).isLessThan(p.worstCaseCallDuration().plusSeconds(1));
        }

        @Test
        @DisplayName("settings whose worst case exceeds the fan-out deadline are rejected at startup")
        void budgetValidated() {
            assertThatThrownBy(() -> new ProviderProperties(Duration.ofSeconds(12), Duration.ofSeconds(5), 3,
                    Duration.ofMillis(500), null, null, null, null, null, null, null, null))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("time budget");
            assertThat(new ProviderProperties(null, null, null, null, null, null, null, null, null, null, null, null)
                    .worstCaseCallDuration()).isLessThanOrEqualTo(Duration.ofSeconds(12));
        }

        @Test
        @DisplayName("the defaults leave room for overhead on an answer at the slowest documented latency (5000 ms)")
        void defaultsCoverSlowestProvider() {
            var defaults = new ProviderProperties(null, null, null, null, null, null, null, null, null, null, null, null);
            assertThat(defaults.perAttemptTimeout()).isEqualTo(Duration.ofMillis(5500));
            assertThat(defaults.worstCaseCallDuration()).isEqualTo(Duration.ofMillis(11500)); // 5.5 s × 2 + 0.5 s
        }
    }

    @Nested
    @DisplayName("cancellation and protection")
    class Cancellation {

        @Test
        @DisplayName("cancelling the call (fan-out deadline) aborts the HTTP exchange: the server sees the client go away")
        void cancellationReachesHttp() throws Exception {
            server.then(slowStream("text/csv", GammaCsvParser.HEADER, 20));
            CompletableFuture<ProviderResponse> call =
                    ProviderClients.gamma(WebClient.builder(), settings(Duration.ofSeconds(10), 1)).search(MAD_JFK);
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> server.requests.get() == 1); // the stream is flowing

            call.cancel(true);

            assertThat(server.clientDisconnected.await(5, TimeUnit.SECONDS)).as("connection closed by the client").isTrue();
            assertThat(call).isCancelled();
        }

        @Test
        @DisplayName("the circuit breaker opens after repeated failures and then fails fast without calling")
        void circuitBreaker() {
            server.then(status(500));
            HttpFlightProvider alpha = ProviderClients.alpha(WebClient.builder(), settings(Duration.ofSeconds(2), 1));
            for (int i = 0; i < 4; i++) {
                assertThatThrownBy(() -> await(alpha.search(MAD_JFK))).isInstanceOf(ExecutionException.class);
            }
            int before = server.requests.get();

            assertThatThrownBy(() -> await(alpha.search(MAD_JFK))).hasCauseInstanceOf(CallNotPermittedException.class);
            assertThat(server.requests).hasValue(before);
        }

        @Test
        @DisplayName("an unreachable provider fails (connection refused), within the connect timeout per attempt")
        void unreachable() {
            server.close();
            assertThatThrownBy(() -> await(ProviderClients.alpha(WebClient.builder(), settings()).search(MAD_JFK)))
                    .isInstanceOf(ExecutionException.class);
        }
    }
}
