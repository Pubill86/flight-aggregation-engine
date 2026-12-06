package com.ota.flights.infrastructure.system;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The REST API and SSE streams over real HTTP (ADR-0008), on the in-process pipeline with real PostgreSQL and
 * Redis. Beta points at a closed port, so every job is PARTIAL.
 */
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "flights.pipeline.mode=in-process", "flights.web.allowed-origins=http://localhost:5173",
        "flights.web.heartbeat=200ms"})
@DisplayName("System: HTTP API")
class HttpApiSystemIT {

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private static final String ROUTE = "origin=MAD&destination=JFK&departureDate=2027-01-15";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        SystemContainers.register(registry, false);
        registry.add("flights.providers.beta", () -> "http://localhost:1");
    }

    @LocalServerPort int port;

    @Test
    @DisplayName("aggregate, follow the job and the changes over SSE, then page through the results")
    void endToEnd() throws Exception {
        List<String> changes = stream("/api/v1/flights/changes?origin=MAD&destination=JFK");
        await().atMost(Duration.ofSeconds(5)).until(() -> changes.contains(":heartbeat")); // subscribed

        HttpResponse<String> started = send("POST", "/api/v1/aggregation/search",
                "{\"origin\":\"MAD\",\"destination\":\"JFK\",\"departureDate\":\"2027-01-15\"}");
        assertThat(started.statusCode()).isEqualTo(202);
        String jobId = JsonPath.read(started.body(), "$.jobId");
        assertThat(started.headers().firstValue("Location")).hasValue("/api/v1/aggregation/" + jobId);

        List<String> jobEvents = stream("/api/v1/aggregation/" + jobId + "/events");
        await().atMost(Duration.ofSeconds(30)).until(() -> jobEvents.stream().anyMatch(l -> l.contains("\"PARTIAL\"")));
        assertThat(jobEvents).anyMatch(l -> l.equals("event:job"));

        String job = get("/api/v1/aggregation/" + jobId).body();
        assertThat((Boolean) JsonPath.read(job, "$.partial")).isTrue();
        assertThat(JsonPath.<List<String>>read(job, "$.providers[?(@.provider=='mock-beta')].errorCode"))
                .containsExactly("PROVIDER_ERROR");

        await().atMost(Duration.ofSeconds(10)).until(() -> changes.stream().anyMatch(l -> l.equals("event:offer-change")));

        // the whole result in one page, then the same walk one offer per page
        HttpResponse<String> all = get("/api/v1/flights/search?" + ROUTE + "&pageSize=100");
        assertThat(all.statusCode()).isEqualTo(200);
        List<String> allIds = JsonPath.read(all.body(), "$.items[*].id");
        assertThat(allIds).hasSizeGreaterThan(1);
        assertThat(JsonPath.<String>read(all.body(), "$.items[0].finalPrice.amount")).matches("\\d+\\.\\d{2}");

        List<String> walked = new ArrayList<>();
        String cursor = null;
        do {
            String page = get("/api/v1/flights/search?" + ROUTE + "&pageSize=1"
                    + (cursor == null ? "" : "&cursor=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8))).body();
            walked.addAll(JsonPath.read(page, "$.items[*].id"));
            cursor = JsonPath.read(page, "$.nextCursor");
        } while (cursor != null);
        assertThat(walked).containsExactlyElementsOf(allIds);
        Set<String> unique = new HashSet<>(walked);
        assertThat(unique).hasSameSizeAs(walked);

        assertThat((Boolean) JsonPath.read(get("/api/v1/flights/search?" + ROUTE + "&pageSize=100").body(), "$.fromCache"))
                .isTrue();

        HttpResponse<String> offer = get("/api/v1/flights/" + allIds.get(0));
        assertThat(offer.statusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("errors are problem+json: tampered cursor, invalid filter, unknown job")
    void errors() throws Exception {
        HttpResponse<String> tampered = get("/api/v1/flights/search?" + ROUTE + "&cursor=dGFtcGVyZWQ.c2ln");
        assertThat(tampered.statusCode()).isEqualTo(400);
        assertThat(tampered.headers().firstValue("Content-Type")).hasValueSatisfying(v -> assertThat(v).contains("problem+json"));
        assertThat(JsonPath.<String>read(tampered.body(), "$.type")).isEqualTo("/problems/invalid-cursor");

        HttpResponse<String> bad = get("/api/v1/flights/search?origin=MADRID");
        assertThat(bad.statusCode()).isEqualTo(400);
        assertThat(JsonPath.<Map<String, String>>read(bad.body(), "$.errors")).containsKey("origin");
        HttpResponse<String> unknown = send("POST", "/api/v1/aggregation/search",
                "{\"origin\":\"XYZ\",\"destination\":\"JFK\",\"departureDate\":\"2030-01-15\"}");
        assertThat(unknown.statusCode()).as("an airport no provider serves").isEqualTo(400);
        assertThat(JsonPath.<Map<String, String>>read(unknown.body(), "$.errors")).containsOnlyKeys("origin");
        assertThat(JsonPath.<Map<String, String>>read(get("/api/v1/flights/search?origin=XYZ").body(), "$.errors"))
                .as("search applies the same airport list").containsEntry("origin", "is not a supported airport");
        HttpResponse<String> carrier = get("/api/v1/flights/search?" + ROUTE + "&carrier=ZZ");
        assertThat(carrier.statusCode()).as("a carrier no provider serves").isEqualTo(400);
        assertThat(JsonPath.<Map<String, String>>read(carrier.body(), "$.errors"))
                .containsExactly(Map.entry("carrier", "is not a supported carrier"));

        HttpResponse<String> currencyOnly = get("/api/v1/flights/search?" + ROUTE + "&currency=EUR");
        assertThat(currencyOnly.statusCode()).as("currency only qualifies maxPrice").isEqualTo(400);
        assertThat(JsonPath.<Map<String, String>>read(currencyOnly.body(), "$.errors"))
                .containsExactly(Map.entry("currency", "only allowed with maxPrice"));

        assertThat(get("/api/v1/aggregation/00000000-0000-0000-0000-000000000000").statusCode()).isEqualTo(404);
        assertThat(send("POST", "/api/v1/admin/dead-letters/replay", "{\"partition\":0,\"offset\":0}").statusCode())
                .as("replay is disabled by default").isEqualTo(404);

        HttpResponse<String> emptyBody = send("POST", "/api/v1/aggregation/search", "");
        assertThat(emptyBody.statusCode()).isEqualTo(400);
        assertThat(JsonPath.<String>read(emptyBody.body(), "$.type")).isEqualTo("/problems/invalid-request");
        HttpResponse<String> wrongMethod = send("DELETE", "/api/v1/flights/search", "");
        assertThat(wrongMethod.statusCode()).as("framework errors keep their status").isEqualTo(405);
        assertThat(wrongMethod.headers().firstValue("Content-Type")).hasValueSatisfying(v -> assertThat(v).contains("problem+json"));
    }

    @Test
    @DisplayName("an idle stream receives a heartbeat comment at the configured interval")
    void heartbeat() {
        List<String> lines = stream("/api/v1/flights/changes");
        await().atMost(Duration.ofSeconds(5)).until(() -> lines.stream().filter(":heartbeat"::equals).count() >= 3);
    }

    @Test
    @DisplayName("OpenAPI documents every endpoint; provider health, actuator health and CORS work")
    void operations() throws Exception {
        String docs = get("/v3/api-docs").body();
        assertThat(JsonPath.<String>read(docs, "$.openapi")).startsWith("3.");
        assertThat(JsonPath.<Map<String, Object>>read(docs, "$.paths")).containsKeys("/api/v1/flights/search",
                "/api/v1/flights/{offerId}", "/api/v1/flights/changes", "/api/v1/aggregation/search",
                "/api/v1/aggregation/{jobId}", "/api/v1/aggregation/{jobId}/events", "/api/v1/providers/health",
                "/api/v1/admin/dead-letters/replay", "/api/v1/airports", "/api/v1/carriers");
        assertThat(JsonPath.<List<String>>read(get("/api/v1/airports").body(), "$.airports"))
                .contains("MAD", "JFK", "BCN").doesNotContain("XYZ");
        assertThat(JsonPath.<List<String>>read(get("/api/v1/carriers").body(), "$.carriers"))
                .contains("IB", "UX", "BA").doesNotContain("ZZ");
        assertThat(get("/swagger-ui.html").statusCode()).isIn(200, 302);

        String health = get("/api/v1/providers/health").body();
        assertThat(JsonPath.<List<String>>read(health, "$[*].provider"))
                .containsExactlyInAnyOrder("mock-alpha", "mock-beta", "mock-gamma");
        assertThat(get("/actuator/health").statusCode()).isEqualTo(200);
        HttpResponse<String> searched = get("/api/v1/flights/search?" + ROUTE);
        assertThat(searched.headers().firstValue("X-Correlation-Id")).isPresent();
        HttpResponse<String> prometheus = get("/actuator/prometheus");
        assertThat(prometheus.statusCode()).isEqualTo(200);
        assertThat(prometheus.body()).contains("http_server_requests_seconds", "flights_sse_streams",
                "flights_search_cache_total", "flights_db_queries_seconds", "flights_provider_circuit_state",
                "flights_provider_retries_total", "flights_provider_bulkhead_available");

        HttpResponse<String> preflight = HTTP.send(HttpRequest.newBuilder(uri("/api/v1/aggregation/search"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "http://localhost:5173").header("Access-Control-Request-Method", "POST").build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(preflight.headers().firstValue("Access-Control-Allow-Origin")).hasValue("http://localhost:5173");
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return HTTP.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> send(String method, String path, String json) throws IOException, InterruptedException {
        return HTTP.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Opens an event stream and collects its lines in the background. */
    private List<String> stream(String path) {
        List<String> lines = new CopyOnWriteArrayList<>();
        Thread.ofVirtual().start(() -> {
            try {
                HTTP.send(HttpRequest.newBuilder(uri(path)).header("Accept", "text/event-stream").build(),
                        HttpResponse.BodyHandlers.ofLines()).body().forEach(lines::add);
            } catch (IOException | InterruptedException e) {
                lines.add("closed: " + e);
            }
        });
        return lines;
    }
}
