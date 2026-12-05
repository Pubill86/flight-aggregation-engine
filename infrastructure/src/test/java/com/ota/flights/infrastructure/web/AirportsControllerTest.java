package com.ota.flights.infrastructure.web;

import com.ota.flights.application.airport.AirportCatalog;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("GET /api/v1/airports")
class AirportsControllerTest {

    private static MockMvc mvc(AirportCatalog catalog) {
        return MockMvcBuilders.standaloneSetup(new AirportsController(catalog))
                .setControllerAdvice(new ApiExceptionHandler()).build();
    }

    @Test
    @DisplayName("lists the supported airport codes, sorted")
    void lists() throws Exception {
        mvc(AirportCatalog.of(List.of("MAD", "JFK", "BCN"))).perform(get("/api/v1/airports"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.airports").value(org.hamcrest.Matchers.contains("BCN", "JFK", "MAD")));
    }

    @Test
    @DisplayName("is an empty list when every airport is accepted")
    void unrestricted() throws Exception {
        mvc(AirportCatalog.unrestricted()).perform(get("/api/v1/airports"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.airports").isEmpty());
    }
}
