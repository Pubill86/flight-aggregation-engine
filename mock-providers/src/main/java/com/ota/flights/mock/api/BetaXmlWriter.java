package com.ota.flights.mock.api;

import com.ota.flights.mock.schedule.MockLeg;
import com.ota.flights.mock.schedule.ProviderQuote;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/** Mock-Beta wire format: deeply nested, OTA-style XML with zero-padded flight numbers (docs/providers/README.md). */
public final class BetaXmlWriter {

    private static final Map<String, String> CABIN_CODES = Map.of(
            "ECONOMY", "Y", "PREMIUM_ECONOMY", "W", "BUSINESS", "C", "FIRST", "F");

    private BetaXmlWriter() {
    }

    public static String write(List<ProviderQuote> quotes) {
        StringBuilder x = new StringBuilder(256 + quotes.size() * 900);
        x.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<AvailabilityResponse version=\"2.1\">\n  <PricedItineraries>\n");
        int sequence = 1;
        for (ProviderQuote q : quotes) {
            x.append("    <PricedItinerary SequenceNumber=\"").append(sequence++).append("\" OfferRef=\"").append(esc(q.offerId())).append("\">\n")
             .append("      <AirItinerary>\n        <OriginDestinationOptions>\n          <OriginDestinationOption>\n");
            for (MockLeg l : q.itinerary().legs()) {
                x.append("            <FlightSegment DepartureDateTime=\"").append(l.departure().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
                 .append("\" ArrivalDateTime=\"").append(l.arrival().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
                 .append("\" FlightNumber=\"").append(String.format("%04d", l.flightNumber())).append("\">\n")
                 .append("              <DepartureAirport LocationCode=\"").append(esc(l.from())).append("\"/>\n")
                 .append("              <ArrivalAirport LocationCode=\"").append(esc(l.to())).append("\"/>\n")
                 .append("              <MarketingAirline Code=\"").append(esc(l.carrier())).append("\"/>\n")
                 .append("            </FlightSegment>\n");
            }
            x.append("          </OriginDestinationOption>\n        </OriginDestinationOptions>\n      </AirItinerary>\n")
             .append("      <AirItineraryPricingInfo>\n        <ItinTotalFare>\n          <BaseFare Amount=\"")
             .append(q.amount().toPlainString()).append("\" CurrencyCode=\"").append(q.currency()).append("\"/>\n")
             .append("        </ItinTotalFare>\n        <FareInfos>\n          <FareInfo CabinCode=\"")
             .append(CABIN_CODES.getOrDefault(q.cabin(), "Y")).append("\" BaggageAllowance=\"").append(q.checkedBags())
             .append("\" Refundable=\"").append(q.refundable()).append("\"/>\n        </FareInfos>\n")
             .append("      </AirItineraryPricingInfo>\n    </PricedItinerary>\n");
        }
        return x.append("  </PricedItineraries>\n</AvailabilityResponse>\n").toString();
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
