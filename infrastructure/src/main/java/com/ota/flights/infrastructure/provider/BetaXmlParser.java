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
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Map;

/**
 * Mock-Beta: deeply nested OTA-style XML (docs/providers/README.md). The parser refuses DOCTYPEs and external
 * entities (XXE). Flight numbers arrive zero-padded; the domain normalizes them.
 */
public final class BetaXmlParser {

    private static final Map<String, CabinClass> CABINS = Map.of(
            "Y", CabinClass.ECONOMY, "W", CabinClass.PREMIUM_ECONOMY, "C", CabinClass.BUSINESS, "F", CabinClass.FIRST);

    private final ProviderId provider;

    public BetaXmlParser(ProviderId provider) {
        this.provider = provider;
    }

    public ProviderResponse parse(String body, ProviderQuery query) {
        Document document = document(body == null ? "" : body);
        Element root = document.getDocumentElement();
        if (!"AvailabilityResponse".equals(root.getTagName())) {
            throw new ProviderProtocolException(provider + " answered XML without AvailabilityResponse");
        }
        OfferCollector collector = new OfferCollector(provider.value(), query);
        NodeList itineraries = root.getElementsByTagName("PricedItinerary");
        for (int i = 0; i < itineraries.getLength(); i++) {
            Element itinerary = (Element) itineraries.item(i);
            collector.add(() -> offer(itinerary));
        }
        return collector.response();
    }

    private ProviderOffer offer(Element itinerary) {
        List<FlightLeg> legs = new ArrayList<>();
        NodeList segments = itinerary.getElementsByTagName("FlightSegment");
        for (int i = 0; i < segments.getLength(); i++) {
            Element s = (Element) segments.item(i);
            legs.add(new FlightLeg(
                    new AirlineCode(attribute(child(s, "MarketingAirline"), "Code")),
                    new FlightNumber(attribute(s, "FlightNumber")),
                    new AirportCode(attribute(child(s, "DepartureAirport"), "LocationCode")),
                    new AirportCode(attribute(child(s, "ArrivalAirport"), "LocationCode")),
                    OffsetDateTime.parse(attribute(s, "DepartureDateTime")),
                    OffsetDateTime.parse(attribute(s, "ArrivalDateTime"))));
        }
        Element fare = child(itinerary, "BaseFare");
        Element info = child(itinerary, "FareInfo");
        CabinClass cabin = CABINS.get(attribute(info, "CabinCode"));
        if (cabin == null) {
            throw new IllegalArgumentException("unknown CabinCode " + attribute(info, "CabinCode"));
        }
        return new ProviderOffer(provider, attribute(itinerary, "OfferRef"), new Itinerary(legs),
                new FareAttributes(cabin, Integer.parseInt(attribute(info, "BaggageAllowance")),
                        bool(attribute(info, "Refundable"))),
                new Money(new BigDecimal(attribute(fare, "Amount")), Currency.getInstance(attribute(fare, "CurrencyCode"))));
    }

    private Document document(String body) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(null);
            return builder.parse(new InputSource(new StringReader(body)));
        } catch (SAXException | IOException e) {
            throw new ProviderProtocolException(provider + " answered invalid XML", e);
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("secure XML parser unavailable", e);
        }
    }

    private static Element child(Element parent, String tag) {
        NodeList nodes = parent.getElementsByTagName(tag);
        if (nodes.getLength() == 0) {
            throw new IllegalArgumentException("missing " + tag);
        }
        return (Element) nodes.item(0);
    }

    private static String attribute(Element element, String name) {
        if (!element.hasAttribute(name)) {
            throw new IllegalArgumentException("missing " + element.getTagName() + "@" + name);
        }
        return element.getAttribute(name).strip();
    }

    private static boolean bool(String value) {
        return switch (value) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("Refundable must be true/false: " + value);
        };
    }
}
