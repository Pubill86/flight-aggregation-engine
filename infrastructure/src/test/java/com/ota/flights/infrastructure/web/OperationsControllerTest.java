package com.ota.flights.infrastructure.web;

import com.ota.flights.infrastructure.messaging.DeadLetterReplayer;
import com.ota.flights.infrastructure.provider.HttpFlightProvider;
import com.ota.flights.infrastructure.provider.ProviderClients;
import com.ota.flights.infrastructure.provider.ProviderProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("Operations API")
class OperationsControllerTest {

    private static final ProviderProperties SETTINGS = new ProviderProperties(null, null, null, null, null, null, null,
            null, null, "http://localhost:1", "http://localhost:1", "http://localhost:1");

    private final HttpFlightProvider alpha = ProviderClients.alpha(WebClient.builder(), SETTINGS);
    private final HttpFlightProvider beta = ProviderClients.beta(WebClient.builder(), SETTINGS);
    private final DeadLetterReplayer replayer = mock(DeadLetterReplayer.class);

    private MockMvc mvc(Optional<DeadLetterReplayer> replay) {
        return MockMvcBuilders.standaloneSetup(new OperationsController(List.of(alpha, beta), replay, 6))
                .setControllerAdvice(new ApiExceptionHandler()).build();
    }

    @Nested
    @DisplayName("GET /api/v1/providers/health")
    class Health {

        @Test
        @DisplayName("reports each provider's circuit state; an OPEN breaker is not available")
        void states() throws Exception {
            beta.circuitBreaker().transitionToOpenState();
            mvc(Optional.empty()).perform(get("/api/v1/providers/health"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].provider").value("mock-alpha"))
                    .andExpect(jsonPath("$[0].circuitState").value("CLOSED"))
                    .andExpect(jsonPath("$[0].available").value(true))
                    .andExpect(jsonPath("$[1].circuitState").value("OPEN"))
                    .andExpect(jsonPath("$[1].available").value(false))
                    .andExpect(jsonPath("$[1].bufferedCalls").value(0));
        }
    }

    @Nested
    @DisplayName("POST /api/v1/admin/dead-letters/replay")
    class Replay {

        @Test
        @DisplayName("replays one dead letter: 202 with its event id")
        void replays() throws Exception {
            when(replayer.replay(2, 41L)).thenReturn(Optional.of(new DeadLetterReplayer.Replayed("event-7")));
            mvc(Optional.of(replayer)).perform(post("/api/v1/admin/dead-letters/replay")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"partition\":2,\"offset\":41}"))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.eventId").value("event-7"));
        }

        @Test
        @DisplayName("a dead letter without an event id header is replayed with eventId null, not an empty string")
        void replaysWithoutEventId() throws Exception {
            when(replayer.replay(2, 41L)).thenReturn(Optional.of(new DeadLetterReplayer.Replayed(null)));
            mvc(Optional.of(replayer)).perform(post("/api/v1/admin/dead-letters/replay")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"partition\":2,\"offset\":41}"))
                    .andExpect(status().isAccepted())
                    // jsonPath treats a null value as absent: check the key is sent with null
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                            .string(org.hamcrest.Matchers.containsString("\"eventId\":null")));
        }

        @Test
        @DisplayName("is 404 when disabled (default, or in-process mode)")
        void disabled() throws Exception {
            mvc(Optional.empty()).perform(post("/api/v1/admin/dead-letters/replay")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"partition\":0,\"offset\":0}"))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.type").value("/problems/not-found"));
        }

        @Test
        @DisplayName("a partition outside the topic or a negative offset is 400, without touching Kafka")
        void validation() throws Exception {
            mvc(Optional.of(replayer)).perform(post("/api/v1/admin/dead-letters/replay")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"partition\":6,\"offset\":-1}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.partition").exists())
                    .andExpect(jsonPath("$.errors.offset").exists());
            verifyNoInteractions(replayer);
        }

        @Test
        @DisplayName("no record at the position is 404")
        void absent() throws Exception {
            when(replayer.replay(anyInt(), anyLong())).thenReturn(Optional.empty());
            mvc(Optional.of(replayer)).perform(post("/api/v1/admin/dead-letters/replay")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"partition\":0,\"offset\":9}"))
                    .andExpect(status().isNotFound());
        }

        @Test
        @DisplayName("a broker failure is 503 unavailable with Retry-After")
        void brokerDown() throws Exception {
            when(replayer.replay(anyInt(), anyLong())).thenThrow(new IllegalStateException("could not replay"));
            mvc(Optional.of(replayer)).perform(post("/api/v1/admin/dead-letters/replay")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"partition\":0,\"offset\":9}"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().exists("Retry-After"))
                    .andExpect(jsonPath("$.type").value("/problems/unavailable"));
        }
    }
}
