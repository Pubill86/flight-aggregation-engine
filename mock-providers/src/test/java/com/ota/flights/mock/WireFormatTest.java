package com.ota.flights.mock;

import com.ota.flights.mock.api.BetaXmlWriter;
import com.ota.flights.mock.api.GammaCsvWriter;
import com.ota.flights.mock.schedule.ProviderCatalog;
import com.ota.flights.mock.schedule.ProviderQuote;
import com.ota.flights.mock.schedule.ScheduleGenerator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Provider wire formats match docs/providers/README.md")
class WireFormatTest {

    private final List<ProviderQuote> quotes = ProviderCatalog.quotes("beta",
            new ScheduleGenerator(0).generate("MAD", "JFK", LocalDate.of(2027, 1, 15)));

    @Test
    @DisplayName("Beta: well-formed nested XML, zero-padded flight numbers, USD base fares, cabin codes")
    void betaXml() throws Exception {
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(BetaXmlWriter.write(quotes).getBytes(StandardCharsets.UTF_8)));
        var itineraries = doc.getElementsByTagName("PricedItinerary");
        assertThat(itineraries.getLength()).isEqualTo(quotes.size());

        Element first = (Element) itineraries.item(0);
        Element segment = (Element) first.getElementsByTagName("FlightSegment").item(0);
        assertThat(segment.getAttribute("FlightNumber")).matches("\\d{4}");
        assertThat(((Element) segment.getElementsByTagName("DepartureAirport").item(0)).getAttribute("LocationCode")).isEqualTo("MAD");
        Element fare = (Element) first.getElementsByTagName("BaseFare").item(0);
        assertThat(fare.getAttribute("CurrencyCode")).isEqualTo("USD");
        assertThat(((Element) first.getElementsByTagName("FareInfo").item(0)).getAttribute("CabinCode")).isIn("Y", "C");
    }

    @Test
    @DisplayName("Beta: an empty result is a valid empty list")
    void betaEmpty() {
        assertThat(BetaXmlWriter.write(List.of())).contains("<PricedItineraries>").contains("</AvailabilityResponse>");
    }

    @Test
    @DisplayName("Gamma: 7 columns, Y/N refundable, legs as CARRIERNUM:FROM-TO:dep/arr joined by '|'")
    void gammaCsv() {
        String line = GammaCsvWriter.line(quotes.getFirst());
        String[] cols = line.split(",");
        assertThat(cols).hasSize(7);
        assertThat(cols[5]).isIn("Y", "N");
        assertThat(cols[6]).matches("([A-Z0-9]{2}\\d{1,4}:[A-Z]{3}-[A-Z]{3}:[0-9T:\\-+Z]+/[0-9T:\\-+Z]+\\|?)+");
        assertThat(GammaCsvWriter.HEADER.split(",")).hasSize(7);
    }

    @Test
    @DisplayName("Gamma: a malformed line has the wrong column count")
    void gammaMalformed() {
        assertThat(GammaCsvWriter.malformed(quotes.getFirst()).split(",")).hasSizeLessThan(7);
    }
}
