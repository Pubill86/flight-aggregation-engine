package com.ota.flights.infrastructure.json;

import com.ota.flights.application.job.ProviderOutcome;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.application.port.in.SearchPage;
import com.ota.flights.application.port.out.OfferChange;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.AirlineCode;
import com.ota.flights.domain.model.AirportCode;
import com.ota.flights.domain.model.CabinClass;
import com.ota.flights.domain.model.FareAttributes;
import com.ota.flights.domain.model.FlightLeg;
import com.ota.flights.domain.model.FlightNumber;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.domain.model.Itinerary;
import com.ota.flights.domain.model.Money;
import com.ota.flights.domain.model.ProviderId;
import com.ota.flights.domain.model.ProviderOffer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Explicit JSON mapping of the values stored in jsonb columns, cached in Redis and carried by Kafka. Hand-written
 * rather than annotation-driven so the domain stays free of framework types. Amounts are strings (a BigDecimal's
 * scale survives) and times are ISO-8601 with their offset (an OffsetDateTime round-trips exactly).
 * <p>
 * Messages ({@link OfferBatch}, {@link OfferChange}) carry {@code schemaVersion}; decoding anything that is not a
 * valid message of a known version throws {@link MalformedMessageException} (non-retryable, ADR-0005).
 */
public final class JsonCodec {

    public static final int SCHEMA_VERSION = 1;

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private JsonCodec() {
    }

    // --- legs and quotes ----------------------------------------------------------------------------------------

    public static String legs(Itinerary itinerary) {
        return legsNode(itinerary).toString();
    }

    public static Itinerary itinerary(String json) {
        return decode(() -> itinerary(MAPPER.readTree(json)));
    }

    private static ArrayNode legsNode(Itinerary itinerary) {
        ArrayNode array = MAPPER.createArrayNode();
        for (FlightLeg leg : itinerary.legs()) {
            array.addObject()
                    .put("carrier", leg.carrier().value())
                    .put("flightNumber", leg.flightNumber().value())
                    .put("origin", leg.origin().value())
                    .put("destination", leg.destination().value())
                    .put("departure", leg.departure().toString())
                    .put("arrival", leg.arrival().toString());
        }
        return array;
    }

    private static Itinerary itinerary(JsonNode legs) {
        List<FlightLeg> result = new ArrayList<>();
        for (JsonNode leg : required(legs, "legs")) {
            result.add(new FlightLeg(
                    new AirlineCode(text(leg, "carrier")),
                    new FlightNumber(text(leg, "flightNumber")),
                    new AirportCode(text(leg, "origin")),
                    new AirportCode(text(leg, "destination")),
                    OffsetDateTime.parse(text(leg, "departure")),
                    OffsetDateTime.parse(text(leg, "arrival"))));
        }
        return new Itinerary(result);
    }

    private static ObjectNode providerOffer(ObjectNode node, ProviderOffer offer) {
        node.put("provider", offer.provider().value());
        node.put("providerOfferId", offer.providerOfferId());
        node.set("legs", legsNode(offer.itinerary()));
        node.put("cabin", offer.fare().cabin().name());
        node.put("checkedBags", offer.fare().checkedBags());
        node.put("refundable", offer.fare().refundable());
        money(node.putObject("basePrice"), offer.basePrice());
        return node;
    }

    private static ProviderOffer providerOffer(JsonNode node) {
        return new ProviderOffer(
                new ProviderId(text(node, "provider")),
                text(node, "providerOfferId"),
                itinerary(node.get("legs")),
                new FareAttributes(CabinClass.valueOf(text(node, "cabin")), required(node.get("checkedBags"), "checkedBags").asInt(),
                        required(node.get("refundable"), "refundable").asBoolean()),
                money(node.get("basePrice")));
    }

    // --- aggregated offer ---------------------------------------------------------------------------------------

    public static String flightOffer(FlightOffer offer) {
        return flightOfferNode(MAPPER.createObjectNode(), offer).toString();
    }

    public static FlightOffer flightOffer(UUID id, String json) {
        return decode(() -> flightOffer(id, MAPPER.readTree(json)));
    }

    private static ObjectNode flightOfferNode(ObjectNode root, FlightOffer offer) {
        providerOffer(root.putObject("selected"), offer.selectedOffer());
        money(root.putObject("basePrice"), offer.basePrice());
        money(root.putObject("markup"), offer.markup());
        money(root.putObject("finalPrice"), offer.finalPrice());
        root.put("offerCount", offer.offerCount());
        return root;
    }

    private static FlightOffer flightOffer(UUID id, JsonNode root) {
        return new FlightOffer(new FlightOfferId(id), providerOffer(required(root.get("selected"), "selected")),
                money(root.get("basePrice")), money(root.get("markup")), money(root.get("finalPrice")),
                required(root.get("offerCount"), "offerCount").asInt());
    }

    // --- cached search page -------------------------------------------------------------------------------------

    public static String searchPage(SearchPage page) {
        ObjectNode root = MAPPER.createObjectNode();
        ArrayNode items = root.putArray("items");
        page.items().forEach(o -> flightOfferNode(items.addObject().put("id", o.id().toString()), o));
        root.put("nextCursor", page.nextCursor());
        return root.toString();
    }

    public static SearchPage searchPage(String json) {
        return decode(() -> {
            JsonNode root = MAPPER.readTree(json);
            List<FlightOffer> items = new ArrayList<>();
            for (JsonNode item : required(root.get("items"), "items")) {
                items.add(flightOffer(UUID.fromString(text(item, "id")), item));
            }
            JsonNode next = root.get("nextCursor");
            return new SearchPage(items, next == null || next.isNull() ? null : next.asString(), false);
        });
    }

    // --- flight.raw: OfferBatch v1 ------------------------------------------------------------------------------

    public static String offerBatch(OfferBatch batch) {
        ObjectNode root = MAPPER.createObjectNode().put("schemaVersion", SCHEMA_VERSION)
                .put("eventId", batch.eventId().toString())
                .put("jobId", batch.jobId() == null ? null : batch.jobId().toString())
                .put("provider", batch.provider().value())
                .put("correlationId", batch.correlationId())
                .put("fetchedAt", batch.fetchedAt().toString());
        route(root.putObject("route"), batch.route());
        ArrayNode offers = root.putArray("offers");
        batch.offers().forEach(o -> providerOffer(offers.addObject(), o));
        return root.toString();
    }

    public static OfferBatch offerBatch(String json) {
        return decode(() -> {
            JsonNode root = MAPPER.readTree(json);
            requireVersion(root);
            List<ProviderOffer> offers = new ArrayList<>();
            for (JsonNode offer : required(root.get("offers"), "offers")) {
                offers.add(providerOffer(offer));
            }
            JsonNode jobId = root.get("jobId");
            return new OfferBatch(UUID.fromString(text(root, "eventId")),
                    jobId == null || jobId.isNull() ? null : UUID.fromString(jobId.asString()),
                    new ProviderId(text(root, "provider")), route(required(root.get("route"), "route")),
                    text(root, "correlationId"),
                    offers, Instant.parse(text(root, "fetchedAt")));
        });
    }

    // --- flight.aggregated: OfferChange v1 ----------------------------------------------------------------------

    /** A change as published: its own id (consumers de-duplicate by it) and the event that caused it. */
    public record PublishedChange(UUID changeId, UUID causationId, OfferChange change) {
    }

    public static String offerChange(UUID changeId, UUID causationId, OfferChange change) {
        ObjectNode root = MAPPER.createObjectNode().put("schemaVersion", SCHEMA_VERSION)
                .put("changeId", changeId.toString())
                .put("causationId", causationId.toString())
                .put("type", change.type().name())
                .put("offerId", change.id().toString())
                .put("firstDepartureAt", change.firstDepartureAt().toString());
        route(root.putObject("route"), change.route());
        if (change.previousPrice() != null) {
            money(root.putObject("previousPrice"), change.previousPrice());
        }
        if (change.newPrice() != null) {
            money(root.putObject("newPrice"), change.newPrice());
        }
        return root.toString();
    }

    public static PublishedChange offerChange(String json) {
        return decode(() -> {
            JsonNode root = MAPPER.readTree(json);
            requireVersion(root);
            JsonNode previous = root.get("previousPrice");
            JsonNode next = root.get("newPrice");
            OfferChange change = new OfferChange(OfferChange.Type.valueOf(text(root, "type")),
                    FlightOfferId.parse(text(root, "offerId")), route(required(root.get("route"), "route")),
                    Instant.parse(text(root, "firstDepartureAt")),
                    previous == null ? null : money(previous), next == null ? null : money(next));
            return new PublishedChange(UUID.fromString(text(root, "changeId")), UUID.fromString(text(root, "causationId")),
                    change);
        });
    }

    // --- job outcomes -------------------------------------------------------------------------------------------

    public static String outcomes(List<ProviderOutcome> outcomes) {
        ArrayNode array = MAPPER.createArrayNode();
        for (ProviderOutcome o : outcomes) {
            ObjectNode node = array.addObject()
                    .put("provider", o.provider().value())
                    .put("status", o.status().name())
                    .put("offers", o.offers())
                    .put("malformedRecords", o.malformedRecords())
                    .put("latency", o.latency().toString());
            if (o.error() != null) {
                node.put("error", o.error());
            }
        }
        return array.toString();
    }

    public static List<ProviderOutcome> outcomes(String json) {
        return decode(() -> {
            List<ProviderOutcome> result = new ArrayList<>();
            for (JsonNode o : MAPPER.readTree(json)) {
                JsonNode error = o.get("error");
                result.add(new ProviderOutcome(new ProviderId(text(o, "provider")),
                        ProviderOutcome.Status.valueOf(text(o, "status")), o.get("offers").asInt(),
                        o.get("malformedRecords").asInt(), Duration.parse(text(o, "latency")),
                        error == null || error.isNull() ? null : error.asString()));
            }
            return result;
        });
    }

    // --- helpers ------------------------------------------------------------------------------------------------

    private static void money(ObjectNode node, Money money) {
        node.put("amount", money.amount().toPlainString());
        node.put("currency", money.currency().getCurrencyCode());
    }

    private static Money money(JsonNode node) {
        required(node, "money");
        return new Money(new BigDecimal(text(node, "amount")), Currency.getInstance(text(node, "currency")));
    }

    private static void route(ObjectNode node, RouteKey route) {
        node.put("origin", route.origin().value())
                .put("destination", route.destination().value())
                .put("departureDate", route.departureDate().toString());
    }

    private static RouteKey route(JsonNode node) {
        return new RouteKey(new AirportCode(text(node, "origin")), new AirportCode(text(node, "destination")),
                LocalDate.parse(text(node, "departureDate")));
    }

    private static void requireVersion(JsonNode root) {
        JsonNode version = root.get("schemaVersion");
        if (version == null || !version.isInt() || version.asInt() != SCHEMA_VERSION) {
            throw new MalformedMessageException("unsupported schemaVersion: " + version);
        }
    }

    private static JsonNode required(JsonNode node, String name) {
        if (node == null || node.isNull()) {
            throw new MalformedMessageException("missing " + name);
        }
        return node;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isString()) {
            throw new MalformedMessageException("missing or non-text field " + field);
        }
        return value.asString();
    }

    /** Any failure to decode becomes one non-retryable type. */
    private static <T> T decode(Supplier<T> decoder) {
        try {
            return decoder.get();
        } catch (MalformedMessageException e) {
            throw e;
        } catch (JacksonException | IllegalArgumentException | NullPointerException | DateTimeParseException
                 | ArithmeticException | IllegalStateException e) {
            throw new MalformedMessageException(e.getClass().getSimpleName() + ": " + e.getMessage(), e);
        }
    }
}
