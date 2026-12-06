package com.ota.flights.infrastructure.web;

import com.ota.flights.application.cursor.InvalidCursorException;
import com.ota.flights.application.port.in.GetFlightOfferUseCase;
import com.ota.flights.application.port.in.InvalidRequestException;
import com.ota.flights.application.port.in.SearchFlightsQuery;
import com.ota.flights.application.port.in.SearchFlightsUseCase;
import com.ota.flights.application.port.in.SearchPage;
import com.ota.flights.domain.model.FlightOffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.eur;
import static com.ota.flights.application.Fixtures.madBcn;
import static com.ota.flights.application.Fixtures.offer;
import static com.ota.flights.application.Fixtures.priced;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("Flights API")
class FlightsControllerTest {

    private static final FlightOffer OFFER = priced(offer(ALPHA, "a-1", madBcn(), eur("100.10")));

    private final AtomicReference<SearchFlightsQuery> received = new AtomicReference<>();
    private SearchFlightsUseCase search = q -> {
        received.set(q);
        return new SearchPage(List.of(OFFER), "next-token", false);
    };
    private GetFlightOfferUseCase offers = id -> id.equals(OFFER.id()) ? Optional.of(OFFER) : Optional.empty();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = build();
    }

    private MockMvc build() {
        return MockMvcBuilders.standaloneSetup(new FlightsController(q -> search.search(q), id -> offers.get(id),
                        new OfferChangeBroadcaster(new SseHub(WebProperties.defaults()))))
                .setControllerAdvice(new ApiExceptionHandler()).build();
    }

    @Nested
    @DisplayName("GET /api/v1/flights/search")
    class Search {

        @Test
        @DisplayName("passes every filter to the use case and returns the page with exact money strings")
        void page() throws Exception {
            mvc.perform(get("/api/v1/flights/search").param("origin", "MAD").param("destination", "BCN")
                            .param("departureDate", DAY.toString()).param("maxPrice", "250.50").param("currency", "EUR")
                            .param("carrier", "IB").param("sort", "PRICE_DESC").param("pageSize", "100")
                            .param("cursor", "abc"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].id").value(OFFER.id().toString()))
                    .andExpect(jsonPath("$.items[0].basePrice.amount").value(OFFER.basePrice().amount().toPlainString()))
                    .andExpect(jsonPath("$.items[0].finalPrice.amount").value(OFFER.finalPrice().amount().toPlainString()))
                    .andExpect(jsonPath("$.items[0].finalPrice.currency").value("EUR"))
                    .andExpect(jsonPath("$.items[0].markup.amount").exists())
                    .andExpect(jsonPath("$.items[0].offerCount").value(1))
                    .andExpect(jsonPath("$.items[0].cheapestOfGroup").value(true))
                    .andExpect(jsonPath("$.items[0].legs[0].departure").value(containsString("+01:00")))
                    .andExpect(jsonPath("$.nextCursor").value("next-token"))
                    .andExpect(jsonPath("$.hasNext").value(true))
                    .andExpect(jsonPath("$.fromCache").value(false));

            assertThat(received.get()).isEqualTo(new SearchFlightsQuery("MAD", "BCN", DAY, new BigDecimal("250.50"),
                    "EUR", "IB", "PRICE_DESC", 100, "abc"));
        }

        @Test
        @DisplayName("omitted filters reach the use case as null (its defaults apply)")
        void defaults() throws Exception {
            mvc.perform(get("/api/v1/flights/search")).andExpect(status().isOk());
            assertThat(received.get()).isEqualTo(new SearchFlightsQuery(null, null, null, null, null, null, null, null, null));
        }

        @Test
        @DisplayName("the last page has a null cursor and hasNext false")
        void lastPage() throws Exception {
            search = q -> new SearchPage(List.of(), null, true);
            mvc.perform(get("/api/v1/flights/search"))
                    .andExpect(jsonPath("$.nextCursor").doesNotExist())
                    .andExpect(jsonPath("$.hasNext").value(false))
                    .andExpect(jsonPath("$.fromCache").value(true));
        }

        @Test
        @DisplayName("a rule violation is 400 invalid-request with field errors")
        void invalidRequest() throws Exception {
            search = q -> {
                throw new InvalidRequestException(Map.of("pageSize", "must be within 1..100"));
            };
            mvc.perform(get("/api/v1/flights/search").param("pageSize", "101"))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.type").value("/problems/invalid-request"))
                    .andExpect(jsonPath("$.title").value("Invalid request"))
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.detail").exists())
                    .andExpect(jsonPath("$.errors.pageSize").value("must be within 1..100"));
        }

        @Test
        @DisplayName("an unparsable date or number is 400 invalid-request naming the parameter, without Java type names")
        void unparsable() throws Exception {
            mvc.perform(get("/api/v1/flights/search").param("departureDate", "15/01/2027"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.type").value("/problems/invalid-request"))
                    .andExpect(jsonPath("$.errors.departureDate").value("must be a date in YYYY-MM-DD format"));
            mvc.perform(get("/api/v1/flights/search").param("pageSize", "many"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.pageSize").value("must be a whole number"));
            mvc.perform(get("/api/v1/flights/search").param("maxPrice", "cheap"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.maxPrice").value("must be a number"));
        }

        @Test
        @DisplayName("a forged or reused cursor is 400 invalid-cursor that tells the client to restart")
        void invalidCursor() throws Exception {
            search = q -> {
                throw new InvalidCursorException("cursor signature does not match");
            };
            mvc.perform(get("/api/v1/flights/search").param("cursor", "forged"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.type").value("/problems/invalid-cursor"))
                    .andExpect(jsonPath("$.detail").value(containsString("without a cursor")));
        }

        @Test
        @DisplayName("an unexpected failure is 500 without the exception's message")
        void unexpected() throws Exception {
            search = q -> {
                throw new IllegalStateException("jdbc:postgresql://secret-host:5432 refused");
            };
            mvc.perform(get("/api/v1/flights/search"))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.type").value("/problems/internal-error"))
                    .andExpect(content().string(not(containsString("secret-host"))));
        }

        @Test
        @DisplayName("an unsupported method keeps its 405 status")
        void methodNotAllowed() throws Exception {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/v1/flights/search"))
                    .andExpect(status().isMethodNotAllowed());
        }
    }

    @Nested
    @DisplayName("GET /api/v1/flights/{offerId}")
    class ById {

        @Test
        @DisplayName("returns the offer")
        void found() throws Exception {
            mvc.perform(get("/api/v1/flights/" + OFFER.id()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(OFFER.id().toString()))
                    .andExpect(jsonPath("$.provider").value("mock-alpha"));
        }

        @Test
        @DisplayName("an unknown id is 404 not-found")
        void unknown() throws Exception {
            mvc.perform(get("/api/v1/flights/00000000-0000-0000-0000-000000000000"))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.type").value("/problems/not-found"));
        }

        @Test
        @DisplayName("an id that is not a UUID is 400 invalid-request")
        void malformed() throws Exception {
            mvc.perform(get("/api/v1/flights/not-a-uuid"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.offerId").value("must be a UUID"));
        }
    }

    @Nested
    @DisplayName("GET /api/v1/flights/changes")
    class Changes {

        @Test
        @DisplayName("opens an event stream (the literal path wins over {offerId})")
        void opens() throws Exception {
            mvc.perform(get("/api/v1/flights/changes").param("origin", "MAD"))
                    .andExpect(status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.request().asyncStarted())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .string("X-Accel-Buffering", "no"));
        }

        @Test
        @DisplayName("an invalid filter is 400 before any stream opens")
        void badFilter() throws Exception {
            mvc.perform(get("/api/v1/flights/changes").param("origin", "MADRID"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.origin").exists());
        }
    }
}
