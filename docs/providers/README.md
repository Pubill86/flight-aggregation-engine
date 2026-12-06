# Mock GDS Provider Contracts

> **Assumption notice.** The brief names the three providers and their formats
> (Alpha = JSON list, Beta = deeply nested XML, Gamma = comma-separated string
> stream) but provides no API specification, endpoints or samples, and no mock
> containers. The contracts below are **our documented assumptions** (spec §16:
> "do not invent provider contracts silently"). They are implemented by the
> `mock-providers` module and consumed by the infrastructure adapters.
> Changing them is a D2 quorum decision.

## Common behavior (all three)

| Aspect | Contract |
|--------|----------|
| Search inputs | origin IATA, destination IATA, departure date (local, `yyyy-MM-dd`) |
| Times | ISO-8601 with the **origin/destination airport's local UTC offset** (ADR-0002) |
| Prices | base fare **without** OTA markup |
| Latency | uniformly random in `[MOCK_LATENCY_MIN_MS, MOCK_LATENCY_MAX_MS]`, default 100–5000 ms |
| Errors | HTTP 500 with probability `MOCK_ERROR_RATE` (default 0.10) |
| Determinism | same route + date ⇒ same flights (seeded), so the three providers overlap and deduplication can be observed; each provider quotes its own price and a subset of flights |
| Dirty data | ~3% of itineraries are deliberately invalid (dead leg / broken connection) to exercise validation |
| Fault control | `PUT /admin/faults` `{"errorRate":0.0-1.0,"latencyMinMs":n,"latencyMaxMs":n}`; `GET /admin/faults` returns the current settings |
| Empty result | valid empty payload (`[]`, empty XML list, header-only CSV), HTTP 200 |
| Bad input | HTTP 400 (missing/invalid parameter) – non-retryable |

## Mock-Alpha – raw JSON list

`GET /alpha/flights?from=MAD&to=JFK&date=2027-01-15` → `200 application/json`

```json
[
  {
    "offerId": "ALPHA-7f3a9c",
    "price": { "amount": 412.30, "currency": "EUR" },
    "cabin": "ECONOMY",
    "checkedBags": 1,
    "refundable": false,
    "segments": [
      { "carrier": "IB", "flightNumber": "3170", "from": "MAD", "to": "LHR",
        "departure": "2027-01-15T08:00:00+01:00", "arrival": "2027-01-15T09:30:00Z" },
      { "carrier": "BA", "flightNumber": "117", "from": "LHR", "to": "JFK",
        "departure": "2027-01-15T11:00:00Z", "arrival": "2027-01-15T14:00:00-05:00" }
    ]
  }
]
```
Missing `cabin`/`checkedBags`/`refundable` ⇒ adapter defaults ECONOMY / 0 / false.

## Mock-Beta – deeply nested XML (OTA-style)

`GET /beta/availability?origin=MAD&destination=JFK&departureDate=2027-01-15` → `200 application/xml`

```xml
<AvailabilityResponse version="2.1">
  <PricedItineraries>
    <PricedItinerary SequenceNumber="1" OfferRef="BETA-000123">
      <AirItinerary>
        <OriginDestinationOptions>
          <OriginDestinationOption>
            <FlightSegment DepartureDateTime="2027-01-15T08:00:00+01:00"
                           ArrivalDateTime="2027-01-15T09:30:00Z" FlightNumber="3170">
              <DepartureAirport LocationCode="MAD"/>
              <ArrivalAirport LocationCode="LHR"/>
              <MarketingAirline Code="IB"/>
            </FlightSegment>
            <FlightSegment ...>...</FlightSegment>
          </OriginDestinationOption>
        </OriginDestinationOptions>
      </AirItinerary>
      <AirItineraryPricingInfo>
        <ItinTotalFare>
          <BaseFare Amount="448.10" CurrencyCode="USD"/>
        </ItinTotalFare>
        <FareInfos>
          <FareInfo CabinCode="Y" BaggageAllowance="1" Refundable="false"/>
        </FareInfos>
      </AirItineraryPricingInfo>
    </PricedItinerary>
  </PricedItineraries>
</AvailabilityResponse>
```
- Flight numbers are **zero-padded** to 4 digits (`117` → `0117`); the domain normalizes them (ADR-0002).
- Prices are quoted in **USD** (exercises currency conversion, ADR-0003).
- `CabinCode`: `Y`=ECONOMY, `W`=PREMIUM_ECONOMY, `C`=BUSINESS, `F`=FIRST.

## Mock-Gamma – comma-separated string stream

`GET /gamma/search?o=MAD&d=JFK&dt=2027-01-15` → `200 text/csv`, streamed line by line (chunked).

```
offer_id,base_price,currency,cabin,bags,refundable,segments
G-55102,405.90,EUR,ECONOMY,0,N,IB3170:MAD-LHR:2027-01-15T08:00+01:00/2027-01-15T09:30Z|BA117:LHR-JFK:2027-01-15T11:00Z/2027-01-15T14:00-05:00
```
- `segments`: `|`-separated legs; each leg `<carrier><number>:<from>-<to>:<departure>/<arrival>`.
- `refundable`: `Y`/`N`.
- ~1% of lines are deliberately **malformed** (wrong column count, unparsable price); the
  adapter must skip the line, count it, and keep the rest of the stream.
- The adapter caps one answer at 16 Mi characters, the body limit of Alpha and Beta: a longer stream is a
  protocol error (not retried), so a runaway answer cannot exhaust memory. Characters are counted, not bytes;
  the CSV is ASCII, so the two agree.
