package com.ota.flights.infrastructure.web;

import com.ota.flights.application.carrier.CarrierCatalog;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("GET /api/v1/carriers")
class CarriersControllerTest {

    private static MockMvc mvc(CarrierCatalog catalog) {
        return MockMvcBuilders.standaloneSetup(new CarriersController(catalog))
                .setControllerAdvice(new ApiExceptionHandler()).build();
    }

    @Test
    @DisplayName("lists the supported carrier codes, sorted")
    void lists() throws Exception {
        mvc(CarrierCatalog.of(List.of("UX", "IB", "BA"))).perform(get("/api/v1/carriers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.carriers").value(org.hamcrest.Matchers.contains("BA", "IB", "UX")));
    }

    @Test
    @DisplayName("is an empty list when every carrier is accepted")
    void unrestricted() throws Exception {
        mvc(CarrierCatalog.unrestricted()).perform(get("/api/v1/carriers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.carriers").isEmpty());
    }
}
