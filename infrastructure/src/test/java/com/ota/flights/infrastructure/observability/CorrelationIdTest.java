package com.ota.flights.infrastructure.observability;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Correlation ids in the logging context")
class CorrelationIdTest {

    @AfterEach
    void clear() {
        MDC.clear();
    }

    @Nested
    @DisplayName("HTTP filter")
    class Filter {

        private final AtomicReference<String> seen = new AtomicReference<>();

        private MockHttpServletResponse call(String header) throws Exception {
            var request = new MockHttpServletRequest("GET", "/api/v1/flights/search");
            if (header != null) {
                request.addHeader(CorrelationIdFilter.HEADER, header);
            }
            var response = new MockHttpServletResponse();
            new CorrelationIdFilter().doFilter(request, response,
                    (req, res) -> seen.set(MDC.get(LogContext.CORRELATION_ID)));
            return response;
        }

        @Test
        @DisplayName("keeps a safe id sent by the client, returns it and clears it after the request")
        void keepsClientId() throws Exception {
            var response = call("checkout-42");

            assertThat(seen).hasValue("checkout-42");
            assertThat(response.getHeader(CorrelationIdFilter.HEADER)).isEqualTo("checkout-42");
            assertThat(MDC.get(LogContext.CORRELATION_ID)).isNull();
        }

        @Test
        @DisplayName("replaces a missing or unsafe id (line breaks, too long) by a generated one")
        void generatesId() throws Exception {
            for (String unsafe : new String[]{null, "a\nforged log line", "x".repeat(65)}) {
                var response = call(unsafe);

                assertThat(seen.get()).hasSize(36).isEqualTo(response.getHeader(CorrelationIdFilter.HEADER));
            }
        }
    }

    @Test
    @DisplayName("a task handed to a worker runs with the caller's context, and the worker's context is restored")
    void propagation() {
        MDC.put(LogContext.CORRELATION_ID, "caller");
        Runnable task = LogContext.propagate(() -> assertThat(MDC.get(LogContext.CORRELATION_ID)).isEqualTo("caller"));
        MDC.clear();
        MDC.put(LogContext.CORRELATION_ID, "worker");

        task.run();

        assertThat(MDC.get(LogContext.CORRELATION_ID)).isEqualTo("worker");
    }
}
