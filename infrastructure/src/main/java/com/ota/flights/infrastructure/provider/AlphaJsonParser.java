package com.ota.flights.infrastructure.provider;

import com.ota.flights.application.port.out.ProviderQuery;
import com.ota.flights.application.port.out.ProviderResponse;
import com.ota.flights.domain.model.AirlineCode;
import com.ota.flights.domain.model.AirportCode;
import com.ota.flights.domain.model.CabinClass;
import com.ota.flights.domain.model.FareAttributes;
import com.ota.flights.domain.model.FlightLeg;
import com.ota.flights.domain.model.FlightNumber;
import com.ota.flights.domain.model.Itinerary;
import com.ota.flights.domain.model.Money;
import com.ota.flights.domain.model.ProviderId;
import com.ota.flights.domain.model.ProviderOffer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;

/** Mock-Alpha: a raw JSON list (docs/providers/README.md). Amounts are read as exact decimals. */
public final class AlphaJsonParser {

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    private final ProviderId provider;

    public AlphaJsonParser(ProviderId provider) {
        this.provider = provider;
    }

    public ProviderResponse parse(String body, ProviderQuery query) {
        JsonNode root;
        try {
            root = MAPPER.readTree(body == null ? "" : body);
        } catch (JacksonException e) {
            throw new ProviderProtocolException(provider + " answered invalid JSON", e);
        }
        if (root == null || !root.isArray()) {
            throw new ProviderProtocolException(provider + " answered JSON that is not a list");
        }
        OfferCollector collector = new OfferCollector(provider.value(), query);
        for (JsonNode node : root) {
            collector.add(() -> offer(node));
        }
        return collector.response();
    }

    private ProviderOffer offer(JsonNode node) {
        JsonNode price = required(node, "price");
        List<FlightLeg> legs = new ArrayList<>();
        for (JsonNode s : required(node, "segments")) {
            legs.add(new FlightLeg(new AirlineCode(text(s, "carrier")), new FlightNumber(text(s, "flightNumber")),
                    new AirportCode(text(s, "from")), new AirportCode(text(s, "to")),
                    OffsetDateTime.parse(text(s, "departure")), OffsetDateTime.parse(text(s, "arrival"))));
        }
        JsonNode amount = required(price, "amount");
        if (!amount.isNumber()) {
            throw new IllegalArgumentException("amount is not a number");
        }
        JsonNode cabin = node.get("cabin");
        JsonNode bags = node.get("checkedBags");
        JsonNode refundable = node.get("refundable");
        return new ProviderOffer(provider, text(node, "offerId"), new Itinerary(legs),
                new FareAttributes(
                        absent(cabin) ? CabinClass.ECONOMY : CabinClass.valueOf(cabin.asString().toUpperCase(Locale.ROOT)),
                        absent(bags) ? 0 : bags.asInt(),
                        !absent(refundable) && refundable.asBoolean()),
                new Money(new BigDecimal(amount.decimalValue().toPlainString()), Currency.getInstance(text(price, "currency"))));
    }

    private static boolean absent(JsonNode node) {
        return node == null || node.isNull();
    }

    private static JsonNode required(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (absent(value)) {
            throw new IllegalArgumentException("missing " + field);
        }
        return value;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = required(node, field);
        if (!value.isString()) {
            throw new IllegalArgumentException(field + " is not text");
        }
        return value.asString();
    }
}
