package com.ota.flights.infrastructure.provider;

import com.ota.flights.application.port.out.ProviderQuery;

import java.time.LocalDate;

import static com.ota.flights.application.Fixtures.airport;

/** Sample answers in the documented wire formats (docs/providers/README.md), for a MAD-JFK query on 2027-01-15. */
public final class ProviderPayloads {

    public static final ProviderQuery MAD_JFK = new ProviderQuery(airport("MAD"), airport("JFK"), LocalDate.of(2027, 1, 15));

    public static final String ALPHA = """
            [
              {"offerId": "ALPHA-7f3a9c", "price": {"amount": 412.30, "currency": "EUR"},
               "cabin": "ECONOMY", "checkedBags": 1, "refundable": false,
               "segments": [
                 {"carrier": "IB", "flightNumber": "3170", "from": "MAD", "to": "LHR",
                  "departure": "2027-01-15T08:00:00+01:00", "arrival": "2027-01-15T09:30:00Z"},
                 {"carrier": "BA", "flightNumber": "117", "from": "LHR", "to": "JFK",
                  "departure": "2027-01-15T11:00:00Z", "arrival": "2027-01-15T14:00:00-05:00"}]},
              {"offerId": "ALPHA-defaults", "price": {"amount": 500, "currency": "EUR"},
               "segments": [{"carrier": "IB", "flightNumber": "6251", "from": "MAD", "to": "JFK",
                  "departure": "2027-01-15T12:00:00+01:00", "arrival": "2027-01-15T14:30:00-05:00"}]},
              {"offerId": "ALPHA-no-price",
               "segments": [{"carrier": "IB", "flightNumber": "1", "from": "MAD", "to": "JFK",
                  "departure": "2027-01-15T12:00:00+01:00", "arrival": "2027-01-15T14:30:00-05:00"}]},
              {"offerId": "ALPHA-no-offset", "price": {"amount": 1, "currency": "EUR"},
               "segments": [{"carrier": "IB", "flightNumber": "2", "from": "MAD", "to": "JFK",
                  "departure": "2027-01-15T12:00:00", "arrival": "2027-01-15T14:30:00-05:00"}]},
              {"offerId": "ALPHA-off-route", "price": {"amount": 1, "currency": "EUR"},
               "segments": [{"carrier": "IB", "flightNumber": "3", "from": "MAD", "to": "BCN",
                  "departure": "2027-01-15T12:00:00+01:00", "arrival": "2027-01-15T13:10:00+01:00"}]}
            ]""";

    public static final String BETA = """
            <?xml version="1.0" encoding="UTF-8"?>
            <AvailabilityResponse version="2.1">
              <PricedItineraries>
                <PricedItinerary SequenceNumber="1" OfferRef="BETA-000123">
                  <AirItinerary><OriginDestinationOptions><OriginDestinationOption>
                    <FlightSegment DepartureDateTime="2027-01-15T08:00:00+01:00" ArrivalDateTime="2027-01-15T09:30:00Z" FlightNumber="3170">
                      <DepartureAirport LocationCode="MAD"/><ArrivalAirport LocationCode="LHR"/><MarketingAirline Code="IB"/>
                    </FlightSegment>
                    <FlightSegment DepartureDateTime="2027-01-15T11:00:00Z" ArrivalDateTime="2027-01-15T14:00:00-05:00" FlightNumber="0117">
                      <DepartureAirport LocationCode="LHR"/><ArrivalAirport LocationCode="JFK"/><MarketingAirline Code="BA"/>
                    </FlightSegment>
                  </OriginDestinationOption></OriginDestinationOptions></AirItinerary>
                  <AirItineraryPricingInfo>
                    <ItinTotalFare><BaseFare Amount="448.10" CurrencyCode="USD"/></ItinTotalFare>
                    <FareInfos><FareInfo CabinCode="C" BaggageAllowance="2" Refundable="true"/></FareInfos>
                  </AirItineraryPricingInfo>
                </PricedItinerary>
                <PricedItinerary SequenceNumber="2" OfferRef="BETA-bad-cabin">
                  <AirItinerary><OriginDestinationOptions><OriginDestinationOption>
                    <FlightSegment DepartureDateTime="2027-01-15T12:00:00+01:00" ArrivalDateTime="2027-01-15T14:30:00-05:00" FlightNumber="6251">
                      <DepartureAirport LocationCode="MAD"/><ArrivalAirport LocationCode="JFK"/><MarketingAirline Code="IB"/>
                    </FlightSegment>
                  </OriginDestinationOption></OriginDestinationOptions></AirItinerary>
                  <AirItineraryPricingInfo>
                    <ItinTotalFare><BaseFare Amount="10" CurrencyCode="USD"/></ItinTotalFare>
                    <FareInfos><FareInfo CabinCode="Z" BaggageAllowance="0" Refundable="false"/></FareInfos>
                  </AirItineraryPricingInfo>
                </PricedItinerary>
              </PricedItineraries>
            </AvailabilityResponse>
            """;

    public static final String GAMMA = """
            offer_id,base_price,currency,cabin,bags,refundable,segments
            G-55102,405.90,EUR,ECONOMY,1,N,IB3170:MAD-LHR:2027-01-15T08:00+01:00/2027-01-15T09:30Z|BA117:LHR-JFK:2027-01-15T11:00Z/2027-01-15T14:00-05:00
            G-broken,N/A,EUR
            G-55103,610.00,EUR,BUSINESS,2,Y,UX91:MAD-JFK:2027-01-15T15:00+01:00/2027-01-15T17:40-05:00
            G-bad-flag,1.00,EUR,ECONOMY,0,X,UX92:MAD-JFK:2027-01-15T16:00+01:00/2027-01-15T18:40-05:00
            """;

    private ProviderPayloads() {
    }
}
