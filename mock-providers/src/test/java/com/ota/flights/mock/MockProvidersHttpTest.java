package com.ota.flights.mock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "mock.faults.error-rate=0", "mock.faults.latency-min-ms=0", "mock.faults.latency-max-ms=0",
        "mock.dirty-rate=0", "mock.malformed-line-rate=0"})
@DisplayName("Mock providers over HTTP")
class MockProvidersHttpTest {

    private final HttpClient http = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    private int port;

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> putFaults(String json) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/admin/faults"))
                .header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(json)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("Alpha answers a JSON list with segments and local offsets")
    void alpha() throws Exception {
        var r = get("/alpha/flights?from=MAD&to=JFK&date=2027-01-15");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.headers().firstValue("Content-Type")).hasValueSatisfying(v -> assertThat(v).contains("json"));
        assertThat(r.body()).startsWith("[").contains("\"segments\"").contains("+01:00").contains("\"currency\":\"EUR\"");
    }

    @Test
    @DisplayName("Beta answers nested XML")
    void beta() throws Exception {
        var r = get("/beta/availability?origin=MAD&destination=JFK&departureDate=2027-01-15");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body()).contains("<AvailabilityResponse").contains("<FlightSegment");
    }

    @Test
    @DisplayName("Gamma streams CSV starting with the header")
    void gamma() throws Exception {
        var r = get("/gamma/search?o=MAD&d=JFK&dt=2027-01-15");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body().lines().findFirst()).contains("offer_id,base_price,currency,cabin,bags,refundable,segments");
        assertThat(r.body().lines().count()).isGreaterThan(1);
    }

    @Test
    @DisplayName("invalid or missing parameters are a non-retryable 400")
    void badRequests() throws Exception {
        assertThat(get("/alpha/flights?from=MADRID&to=JFK&date=2027-01-15").statusCode()).isEqualTo(400);
        assertThat(get("/alpha/flights?from=MAD&to=JFK&date=15-01-2027").statusCode()).isEqualTo(400);
        assertThat(get("/alpha/flights?from=MAD&to=MAD&date=2027-01-15").statusCode()).isEqualTo(400);
        assertThat(get("/beta/availability?origin=MAD").statusCode()).isEqualTo(400);
    }

    @Test
    @DisplayName("fault injection: errorRate 1 makes the provider answer 500, then it recovers")
    void faults() throws Exception {
        try {
            assertThat(putFaults("{\"errorRate\":1.0,\"latencyMinMs\":0,\"latencyMaxMs\":0}").statusCode()).isEqualTo(200);
            assertThat(get("/alpha/flights?from=MAD&to=JFK&date=2027-01-15").statusCode()).isEqualTo(500);
            assertThat(get("/admin/faults").body()).contains("\"errorRate\":1.0");
        } finally {
            putFaults("{\"errorRate\":0.0,\"latencyMinMs\":0,\"latencyMaxMs\":0}");
        }
        assertThat(get("/alpha/flights?from=MAD&to=JFK&date=2027-01-15").statusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("invalid fault settings are rejected with 400")
    void invalidFaults() throws Exception {
        assertThat(putFaults("{\"errorRate\":2.0,\"latencyMinMs\":0,\"latencyMaxMs\":0}").statusCode()).isEqualTo(400);
    }

    @Test
    @DisplayName("actuator health is UP (used by docker compose health checks)")
    void health() throws Exception {
        var r = get("/actuator/health");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body()).contains("UP");
    }
}
