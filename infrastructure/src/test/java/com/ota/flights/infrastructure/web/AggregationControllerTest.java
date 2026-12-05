package com.ota.flights.infrastructure.web;

import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.job.ProviderOutcome;
import com.ota.flights.application.port.in.AggregateFlightsUseCase;
import com.ota.flights.application.port.in.AggregationRequest;
import com.ota.flights.application.port.in.InvalidRequestException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.BETA;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.airport;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("Aggregation API")
class AggregationControllerTest {

    static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");
    static final AggregationRequest MAD_BCN = new AggregationRequest(airport("MAD"), airport("BCN"), DAY);

    private final Map<UUID, AggregationJob> jobs = new HashMap<>();
    private Function<AggregationRequest, AggregationJob> start = r -> AggregationJob.pending(UUID.randomUUID(), r, NOW);
    private AggregationRequest received;

    private final AggregateFlightsUseCase useCase = new AggregateFlightsUseCase() {
        @Override
        public AggregationJob start(AggregationRequest request) {
            received = request;
            AggregationJob job = start.apply(request);
            jobs.put(job.id(), job);
            return job;
        }

        @Override
        public Optional<AggregationJob> status(UUID jobId) {
            return Optional.ofNullable(jobs.get(jobId));
        }
    };

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AggregationController(useCase,
                    new JobEventStreams(new SseHub(WebProperties.defaults()), useCase)))
            .setControllerAdvice(new ApiExceptionHandler()).build();

    static AggregationJob partial() {
        return AggregationJob.pending(UUID.randomUUID(), MAD_BCN, NOW).running().finish(List.of(
                ProviderOutcome.succeeded(ALPHA, 12, 1, Duration.ofMillis(800)),
                ProviderOutcome.failed(BETA, Duration.ofMillis(40), "Connection refused: mock-beta/10.0.0.7:8090")),
                NOW.plusSeconds(3));
    }

    @Nested
    @DisplayName("POST /api/v1/aggregation/search")
    class Start {

        @Test
        @DisplayName("starts a job: 202, Location of the job, PENDING body")
        void accepted() throws Exception {
            MvcResult result = mvc.perform(post("/api/v1/aggregation/search").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"origin\":\"mad\",\"destination\":\"BCN\",\"departureDate\":\"2027-01-15\"}"))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.status").value("PENDING"))
                    .andExpect(jsonPath("$.origin").value("MAD"))
                    .andReturn();
            String jobId = com.jayway.jsonpath.JsonPath.read(result.getResponse().getContentAsString(), "$.jobId");
            assertThat(result.getResponse().getHeader("Location")).isEqualTo("/api/v1/aggregation/" + jobId);
            assertThat(received).isEqualTo(MAD_BCN);
        }

        @Test
        @DisplayName("invalid or missing fields are 400 with one error per field")
        void invalidFields() throws Exception {
            mvc.perform(post("/api/v1/aggregation/search").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"origin\":\"MADRID\",\"departureDate\":\"tomorrow\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.type").value("/problems/invalid-request"))
                    .andExpect(jsonPath("$.errors.origin").exists())
                    .andExpect(jsonPath("$.errors.destination").value("is required"))
                    .andExpect(jsonPath("$.errors.departureDate").exists());
        }

        @Test
        @DisplayName("a missing or malformed body is 400 invalid-request")
        void badBody() throws Exception {
            mvc.perform(post("/api/v1/aggregation/search").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.body").exists());
            mvc.perform(post("/api/v1/aggregation/search").contentType(MediaType.APPLICATION_JSON))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.type").value("/problems/invalid-request"));
        }

        @Test
        @DisplayName("a use-case rule (same origin and destination, past date) is 400")
        void ruleViolation() throws Exception {
            start = r -> {
                throw new InvalidRequestException(Map.of("destination", "must differ from origin"));
            };
            mvc.perform(post("/api/v1/aggregation/search").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"origin\":\"MAD\",\"destination\":\"MAD\",\"departureDate\":\"2027-01-15\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.destination").value("must differ from origin"));
        }

        @Test
        @DisplayName("a job rejected for capacity is 503 capacity-exhausted with Retry-After and the job id")
        void capacity() throws Exception {
            start = r -> AggregationJob.pending(UUID.randomUUID(), r, NOW).fail(AggregationJob.CAPACITY_EXHAUSTED, NOW);
            mvc.perform(post("/api/v1/aggregation/search").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"origin\":\"MAD\",\"destination\":\"BCN\",\"departureDate\":\"2027-01-15\"}"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Retry-After", "5"))
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.type").value("/problems/capacity-exhausted"))
                    .andExpect(jsonPath("$.jobId").exists());
        }
    }

    @Nested
    @DisplayName("GET /api/v1/aggregation/{jobId}")
    class Status {

        @Test
        @DisplayName("a PARTIAL job names the failing provider with a coarse error code, never the raw error")
        void partialJob() throws Exception {
            AggregationJob job = partial();
            jobs.put(job.id(), job);
            mvc.perform(get("/api/v1/aggregation/" + job.id()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("PARTIAL"))
                    .andExpect(jsonPath("$.partial").value(true))
                    .andExpect(jsonPath("$.offersReceived").value(12))
                    .andExpect(jsonPath("$.providers[1].provider").value("mock-beta"))
                    .andExpect(jsonPath("$.providers[1].status").value("FAILED"))
                    .andExpect(jsonPath("$.providers[1].errorCode").value("PROVIDER_ERROR"))
                    .andExpect(jsonPath("$.providers[0].errorCode").doesNotExist())
                    .andExpect(jsonPath("$.completedAt").value("2027-01-01T00:00:03Z"))
                    .andExpect(content().string(not(containsString("10.0.0.7"))));
        }

        @Test
        @DisplayName("an internal failure reason is reduced to a fixed text")
        void internalReason() throws Exception {
            AggregationJob job = AggregationJob.pending(UUID.randomUUID(), MAD_BCN, NOW).running()
                    .fail("internal error: NullPointerException at Foo.java:12", NOW);
            jobs.put(job.id(), job);
            mvc.perform(get("/api/v1/aggregation/" + job.id()))
                    .andExpect(jsonPath("$.failureReason").value("internal error"));
        }

        @Test
        @DisplayName("an unknown job is 404, a malformed id 400")
        void errors() throws Exception {
            mvc.perform(get("/api/v1/aggregation/" + UUID.randomUUID())).andExpect(status().isNotFound());
            mvc.perform(get("/api/v1/aggregation/42"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.jobId").value("must be a UUID"));
        }
    }

    @Nested
    @DisplayName("GET /api/v1/aggregation/{jobId}/events")
    class Events {

        @Test
        @DisplayName("a final job yields one job event with its id, then the stream completes")
        void finalJob() throws Exception {
            AggregationJob job = partial();
            jobs.put(job.id(), job);
            MvcResult result = mvc.perform(get("/api/v1/aggregation/" + job.id() + "/events"))
                    .andExpect(request().asyncStarted())
                    .andReturn();
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5))
                    .until(() -> result.getResponse().getContentAsString().contains("event:job"));
            String body = result.getResponse().getContentAsString();
            assertThat(body).contains("id:" + job.id() + ":PARTIAL").contains("\"status\":\"PARTIAL\"").contains("retry:");
        }

        @Test
        @DisplayName("an unknown job is 404 problem+json, not an open stream")
        void unknown() throws Exception {
            mvc.perform(get("/api/v1/aggregation/" + UUID.randomUUID() + "/events"))
                    .andExpect(status().isNotFound())
                    .andExpect(request().asyncNotStarted())
                    .andExpect(jsonPath("$.type").value("/problems/not-found"));
        }
    }
}
