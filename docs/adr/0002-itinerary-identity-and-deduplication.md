# ADR-0002: Itinerary identity, fingerprint and deduplication key

- Status: Accepted (phase 1)
- Refines: spec §3.3

## Context
The brief defines identical itineraries as "same airline, flight numbers,
connections, and departure times". The spec additionally asks to consider fare
attributes so commercially different offers are not merged, *and* to put a
unique constraint on the itinerary fingerprint. Those two cannot be one key.

## Decision

### 1. `ItineraryFingerprint` – identity of the *journey*
SHA-256 (lower-case hex, 64 chars) of a versioned canonical string:

```
v1|<carrier>|<flightNo>|<origin>|<destination>|<departureUtc>;<next leg>...
```

- `carrier`, airports: upper-case IATA codes.
- `flightNo`: numeric part without leading zeros + optional upper-case suffix
  (`0123` → `123`, `12a` → `12A`).
- `departureUtc`: `OffsetDateTime.toInstant()` in ISO-8601 (`2026-12-03T09:15:00Z`),
  so `10:15+01:00` and `09:15Z` are the same departure.
- Legs in travel order (order is significant).
- Departure truncated to the minute: schedules are minute-precise, so stray
  seconds or milliseconds in one feed must not split a group.
- **Provider contract requirement:** legs must carry the *origin airport's local
  UTC offset*. The fingerprint is offset-independent, but
  `Itinerary.departureDate()` (the searchable date) is the local date at origin,
  so a feed sending UTC would shift late-evening/early-morning flights to the
  wrong day. Phase 2 adapter contract tests must assert this (or adapters resolve
  the airport time zone).
- Arrival time excluded: not part of the brief's identity, and providers often
  disagree by a few minutes on arrival.
- Independent of provider and price.
- The `v1` prefix allows evolving the canonical form with a controlled backfill.

### 2. `OfferGroupKey` – unit of deduplication
`OfferGroupKey = (ItineraryFingerprint, FareAttributes)` where
`FareAttributes = (CabinClass, checkedBags, refundable)`.
Offers are collapsed only when the whole key is equal. Adapters must map missing
attributes to explicit documented defaults (ECONOMY, 0 bags, non-refundable).

### 3. Cheapest selection
Within a group, compare base prices **converted to the selling currency**
(ADR-0003). Ties are broken by `(providerId, providerOfferId)` lexical order so
the winner is deterministic across replays.

### 4. Re-quotes inside one batch
`(provider, providerOfferId)` identifies one quote. If it appears several times in
one batch, the **last occurrence wins** before validation and grouping (the
superseded ones count as collapsed duplicates). This keeps the domain consistent
with `UNIQUE(provider_id, provider_offer_id)`.

## Consequences
- PostgreSQL: `itinerary.fingerprint UNIQUE`, `flight_offer (itinerary_id, cabin,
  checked_bags, refundable) UNIQUE`, `provider_offer (provider_id,
  provider_offer_id) UNIQUE`.
- Kafka key for normalized/aggregated events = fingerprint (all fares of one
  journey land on one partition).
