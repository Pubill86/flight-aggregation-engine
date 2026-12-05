package com.ota.flights.infrastructure.provider;

import com.ota.flights.application.port.out.ProviderQuery;
import com.ota.flights.application.port.out.ProviderResponse;
import com.ota.flights.application.port.out.RouteKey;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.File;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.ota.flights.application.Fixtures.airport;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * The adapters against the real mock-providers application (docs/providers/README.md), started from its built jar
 * as a separate process (no module depends on mock-providers). Skipped if the jar has not been built.
 */
@DisplayName("Adapters against the mock-providers application")
class MockProvidersContractIT {

    private static final Path JAR = Path.of("..", "mock-providers", "target", "mock-providers-0.1.0-SNAPSHOT.jar");
    private static Process process;
    private static String url;
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private static final List<ProviderQuery> QUERIES = List.of(
            new ProviderQuery(airport("MAD"), airport("JFK"), LocalDate.now().plusDays(30)),
            new ProviderQuery(airport("BCN"), airport("LHR"), LocalDate.now().plusDays(31)),
            new ProviderQuery(airport("MAD"), airport("CDG"), LocalDate.now().plusDays(32)));

    @BeforeAll
    static void start() throws Exception {
        Assumptions.assumeTrue(Files.exists(JAR), "mock-providers jar not built: " + JAR.toAbsolutePath());
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        String javaBin = ProcessHandle.current().info().command().orElse("java");
        ProcessBuilder builder = new ProcessBuilder(javaBin, "-Xmx256m", "-jar", JAR.toAbsolutePath().toString())
                .redirectErrorStream(true)
                .redirectOutput(new File("target/mock-providers-it.log"));
        builder.environment().putAll(Map.of("PORT", String.valueOf(port), "MOCK_ERROR_RATE", "0",
                "MOCK_LATENCY_MIN_MS", "0", "MOCK_LATENCY_MAX_MS", "20", "MOCK_MALFORMED_LINE_RATE", "0.3"));
        process = builder.start();
        url = "http://127.0.0.1:" + port;
        await("mock-providers health").atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofMillis(250))
                .ignoreExceptionsInstanceOf(java.io.IOException.class)
                .until(() -> {
                    assertThat(process.isAlive()).as("mock-providers exited; see target/mock-providers-it.log").isTrue();
                    return HTTP.send(HttpRequest.newBuilder(URI.create(url + "/actuator/health")).build(),
                            HttpResponse.BodyHandlers.ofString()).statusCode() == 200;
                });
    }

    @AfterAll
    static void stop() throws Exception {
        if (process != null) {
            process.destroy();
            process.waitFor(10, TimeUnit.SECONDS);
        }
    }

    @AfterEach
    void resetFaults() throws Exception {
        setFaults("{\"errorRate\":0.0,\"latencyMinMs\":0,\"latencyMaxMs\":20}");
    }

    private static void setFaults(String json) throws Exception {
        var response = HTTP.send(HttpRequest.newBuilder(URI.create(url + "/admin/faults"))
                .header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(json)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isBetween(200, 299);
    }

    private static ProviderProperties settings() {
        return new ProviderProperties(null, Duration.ofSeconds(5), 2, Duration.ofMillis(100), null, null, null, null,
                null, url, url, url);
    }

    @Test
    @DisplayName("every provider answers parseable offers on the queried route; Gamma's broken lines are counted")
    void formats() throws Exception {
        int gammaMalformed = 0;
        for (ProviderQuery query : QUERIES) {
            RouteKey route = new RouteKey(query.origin(), query.destination(), query.departureDate());
            for (var provider : ProviderClients.create(WebClient.builder(), settings())) {
                ProviderResponse response = provider.search(query).get(30, TimeUnit.SECONDS);
                assertThat(response.offers()).as(provider.id() + " " + route.asKey()).isNotEmpty()
                        .allSatisfy(o -> assertThat(RouteKey.of(o)).isEqualTo(route))
                        .allSatisfy(o -> assertThat(o.provider()).isEqualTo(provider.id()));
                if (provider.id().equals(ProviderClients.GAMMA)) {
                    gammaMalformed += response.malformedRecords();
                }
            }
        }
        assertThat(gammaMalformed).as("malformed Gamma lines counted at a 30% rate").isPositive();
    }

    @Test
    @DisplayName("the three providers quote overlapping journeys, so offers can be de-duplicated")
    void overlap() throws Exception {
        ProviderQuery query = QUERIES.getFirst();
        Set<Object> seen = new HashSet<>();
        Set<Object> shared = new HashSet<>();
        for (var provider : ProviderClients.create(WebClient.builder(), settings())) {
            Set<Object> groups = provider.search(query).get(30, TimeUnit.SECONDS).offers().stream()
                    .map(o -> o.itinerary().fingerprint()).collect(Collectors.toSet());
            groups.forEach(g -> {
                if (!seen.add(g)) {
                    shared.add(g);
                }
            });
        }
        assertThat(shared).isNotEmpty();
    }

    @Test
    @DisplayName("injected HTTP 500s are retried and then fail the call (the job records the provider as FAILED)")
    void faults() throws Exception {
        setFaults("{\"errorRate\":1.0,\"latencyMinMs\":0,\"latencyMaxMs\":0}");

        assertThatThrownBy(() -> ProviderClients.alpha(WebClient.builder(), settings()).search(QUERIES.getFirst())
                .get(30, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);
    }

    @Test
    @DisplayName("injected latency beyond the per-attempt timeout fails the call within the worst case")
    void latency() throws Exception {
        setFaults("{\"errorRate\":0.0,\"latencyMinMs\":3000,\"latencyMaxMs\":3000}");
        var p = new ProviderProperties(null, Duration.ofSeconds(1), 2, Duration.ofMillis(100), null, null, null, null,
                null, url, url, url);
        long start = System.nanoTime();

        assertThatThrownBy(() -> ProviderClients.beta(WebClient.builder(), p).search(QUERIES.getFirst())
                .get(30, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(p.worstCaseCallDuration().plusSeconds(1));
    }

}
