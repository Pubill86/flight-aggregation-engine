# Design Review of the Master Specification

Reviewer: software-architect (orchestrated session), 2026-12-03.
Inputs: `docs/requirements/assignment-brief.md`, `docs/requirements/project-specification.md`.

The specification is broadly sound and covers the brief. This review lists where
it is **ambiguous, contradictory, under-specified or over-engineered** for the
brief, and what we decided instead. Each decision that changes or fills a gap in
the specification has an ADR.

## 1. Verdict summary

| # | Area | Spec says | Issue | Decision | ADR |
|---|------|-----------|-------|----------|-----|
| 1 | Layering | "logically separated packages" | Packages cannot *enforce* that the domain is framework-free; the brief makes isolation a hard constraint. | Maven multi-module (`domain`, `application`, `infrastructure`) + ArchUnit. `domain` has zero compile dependencies. | 0001 |
| 2 | Dedup identity | Fingerprint of legs **and** "consider fare attributes" | Two identities are mixed. If fare attributes go into the fingerprint, the `UNIQUE(fingerprint)` on Itinerary breaks; if they don't, an Economy and a Business fare get merged. | Two keys: `ItineraryFingerprint` (legs only, SHA-256, stored on each `provider_offer` row) and `OfferGroupKey` = fingerprint + `FareAttributes` (dedup unit; `flight_offer.id` is derived from it). There is no itinerary table. | 0002 |
| 3 | Fingerprint canonical form | "canonical representation" | Not defined. Providers differ in flight-number padding (`IB0123` vs `IB123`), case, time offsets. | Versioned canonical string `v1|AA|123|MAD|BCN|<UTC instant>;...`; flight numbers without leading zeros; times as UTC instants. Arrival time excluded (providers disagree on it; it is not part of the brief's identity). | 0002 |
| 4 | Currency | "BigDecimal", "unsupported currencies" | Cheapest selection across providers quoting in different currencies is undefined; a max-price filter and a price-ordered keyset cursor are meaningless across currencies. | A single configurable **selling currency** (default EUR). Offers are converted through an `ExchangeRates` domain port *before* comparison; no rate = unsupported currency = rejected offer. | 0003 |
| 5 | Rounding | "consistent rounding policy" | Not defined; rounding twice (after conversion and after markup) causes off-by-one-cent drift. | Full precision through conversion and markup; round **once** to the currency's minor units with `HALF_UP`. | 0003 |
| 6 | Markup applied once | Stated | Needs to be *structurally* guaranteed under Kafka redelivery. | `FlightOffer` can only be created by `PricingService` from a `ProviderOffer` base price; it has no re-price operation; persistence stores base and final. Re-pricing always starts from base price, so it is idempotent. | 0003 |
| 7 | Cheapest-offer ties | Not addressed | Non-deterministic winner on equal prices breaks idempotency and causes cache churn. | Tie-break by `(providerId, providerOfferId)` lexical order. | 0002 |
| 8 | Kafka pipeline | 5 topics: raw, normalized, validated, aggregated, dlq | `normalized → validated` is a pure, cheap function; an extra hop adds latency, a serialization round-trip and another failure mode with no benefit. Aggregation needs the *set* of offers per fingerprint, which a stream cannot hold reliably. | Adapters normalize; `flight.raw` (key = route) → one ingestion consumer validates, deduplicates, upserts `provider_offer` and recomputes the cheapest offer per group **from PostgreSQL** in one transaction → outbox → `flight.aggregated` (key = `offerId`). Plus `flight.raw.dlq`. | 0005 |
| 9 | Volume sizing | 100k–1M/day | 1M/day is ~12 msg/s average. Even a burst of the full day in 10 min (~1.7k/s) fits a single PostgreSQL with batched `INSERT … ON CONFLICT`. Partitioning, Kafka streams state stores, etc. are not justified. | Size for bursts: batch upserts (500–1000 rows), 6 partitions per topic, consumer concurrency 3. Re-evaluate only with measurements. | 0005 |
| 10 | Pagination | Keyset | Agreed. Price changes between pages can cause skips/duplicates. | Keyset on `(final_price, flight_offer_id)`; opaque, HMAC-signed cursor that carries the sort and filter hash so it cannot be reused with other filters; documented "snapshot-free" semantics. | 0004 |
| 11 | Dead legs | "dead legs or unusable flight data" | Term undefined. | A leg is *dead* if it is unusable to sell: missing/invalid carrier or flight number, invalid airports, origin = destination, non-positive or implausible (> 20 h) duration. Itinerary-level: broken chain, MCT, max layover, cycles (revisiting an airport), too many legs. All thresholds configurable via `ValidationPolicy`. | 0006 |
| 12 | Departure date | Search filter | Instants have no "date"; the date that a traveler searches is the local date at the origin. | Keep `OffsetDateTime` as given by the provider (local time + offset); `departureDate` = local date of the first leg; fingerprint uses the UTC instant. | 0002 |
| 13 | Mock providers | "Integrate the provided mock API containers if they already exist" | None are provided. | We build them (one small module, three endpoints) with documented contracts in `docs/providers/` and configurable latency (100–5000 ms) and error rate. Clearly marked as assumptions. | phase 2 |
| 14 | JUnit 5 | Mandated | Spring Boot 4.2 manages JUnit Jupiter **6.x**. Same Jupiter API, Java 17+ baseline. | Use the Boot-managed Jupiter 6 (API-compatible with "JUnit 5" tests). | – |
| 15 | Scope | K8s, Helm, Grafana, Gatling, outbox, SSE | Correct for production, large for an interview. | Delivered in phases; each phase is runnable. K8s/Grafana are last and optional. | – |

## 2. Domain model (phase 1)

```mermaid
classDiagram
    class FlightLeg {
      AirlineCode carrier
      FlightNumber flightNumber
      AirportCode origin
      AirportCode destination
      OffsetDateTime departure
      OffsetDateTime arrival
    }
    class Itinerary {
      List~FlightLeg~ legs
      fingerprint() ItineraryFingerprint
      layovers() List~Duration~
    }
    class ProviderOffer {
      ProviderId provider
      String providerOfferId
      Itinerary itinerary
      FareAttributes fare
      Money basePrice
    }
    class FlightOffer {
      FlightOfferId id
      ProviderOffer selectedOffer
      Money basePrice
      Money markup
      Money finalPrice
      int offerCount
    }
    class SearchCriteria
    Itinerary "1" *-- "1..n" FlightLeg
    ProviderOffer --> Itinerary
    FlightOffer --> ProviderOffer : cheapest
```

Domain services:

| Service | Responsibility |
|---------|----------------|
| `ItineraryValidator` | Applies `ValidationPolicy`; returns `ValidationResult` with typed `Violation`s (no exceptions for bad provider data). |
| `OfferValidator` | Itinerary rules plus price, currency and departure in the future. |
| `ItineraryFingerprint.of` | Canonical form + SHA-256 (see ADR-0002). |
| `CheapestOfferSelector` | Groups by `OfferGroupKey`, converts to selling currency, picks cheapest with deterministic tie-break. |
| `PricingService` | `finalPrice = base × (1 + markupRate)`, single rounding. Only factory of `FlightOffer`. |
| `FlightAggregationService` | Domain façade: validate → dedup → select → price, returns `AggregationResult` with counters (received, rejected by reason, duplicates collapsed, priced). |

## 3. Phase plan

| Phase | Scope | Gate |
|-------|-------|------|
| **1** | Maven skeleton, `domain` module, unit tests, ArchUnit isolation test, ADRs 0001–0004, 0006 | D3 quorum |
| 2 | `application` module: use cases (`SearchFlightsUseCase`, `AggregateFlightsUseCase`, `IngestFlightsUseCase`), ports, cursor codec (HMAC signature + filterHash checks, ADR-0004), idempotency logic and its unit tests; mock providers + their contracts | D3 |
| 3 | `infrastructure`: provider adapters (WebClient, Resilience4j) with contract tests; PostgreSQL + Flyway; Redis; Kafka pipeline + outbox + DLQ; Testcontainers ITs | D3 |
| 4 | REST API + OpenAPI + SSE; React dashboard | D3 |
| 5 | Docker Compose full stack; observability; performance scenarios (k6) | D3 |
| 6 | K8s manifests, README, diagrams polish | D3 |

### Phase 3 entry criteria (from the phase-2 gate)
**Status (2026-12-04): all five met; Phase 3 gate APPROVED 3/3 (quorum log #9–10).**
Deferred to Phase 4: REST/SSE endpoints and the DLQ replay endpoint
(`DeadLetterReplayer` exists). Tracked LOW items N1–N4 are in quorum log #10.

Phase 3 is done only when these exist, in addition to its scope above:
1. **Shared port contract tests.** Abstract `*ContractTest` suites for
   `IdempotencyGuard`, `UnitOfWork`, `ProviderOfferRepository`,
   `FlightOfferRepository`, `ProcessedEventRepository` and `SearchCachePort`, run
   against both the in-memory fakes and the real Redis/PostgreSQL adapters.
2. **Real rollback and concurrency.** A Testcontainers test that `UnitOfWork`
   rolls back every write. A test that ingests an Alpha batch and a Beta batch for
   the same group concurrently, at the adapter's configured isolation level
   (READ COMMITTED), and ends with the cheaper winner and
   `offerCount = 2` (ADR-0007 lock contract). A test that `record` fails on a
   duplicate event id.
3. **Deterministic fan-out timing.** Inject a time source (`Clock`/ticker) into
   `ProviderFanOut`, so the deadline tests do not wait on the wall clock.
4. **Adapter behavior.** Cancellation propagates to the HTTP call. The per-attempt
   timeout × attempts fits the 12 s deadline. Malformed records are counted, not
   fatal (WireMock or mock-providers contract tests).
5. **Open issues** 1–6 of ADR-0005 are resolved before ADR-0005 is ratified.
   Awaitility and Testcontainers are added as test dependencies.

### Phase 4 status and Phase 5 entry criteria
**Status (2026-12-05): Phase 4 gate APPROVED 3/3 (quorum log #13).** REST API,
OpenAPI, SSE (ADR-0008, quorum #11–12) and the React dashboard in `frontend/`.
Deferred dashboard items are listed in
[limitations-and-trade-offs.md](../../delivery-files/limitations-and-trade-offs.md#dashboard).

Phase 5 is done only when these exist, in addition to its scope above:
1. **Same origin for the dashboard.** In Docker Compose a reverse proxy serves the
   dashboard and `/api` from one origin, with response buffering off for
   `text/event-stream` and read timeouts longer than the 15 s heartbeat. CORS
   stays off.
2. **Frontend checks in the build.** The frontend image build runs `npm test` and
   `npm run build`; `mvn verify` does not cover them.
3. **Scripted browser smoke test.** The COMPLETED and PARTIAL flows run against
   the composed stack (k6 browser or Playwright), replacing the manual check.

### Phase 5 status
**Status (2026-12-05): Phase 5 gate APPROVED 3/3 (quorum log #14–15).** All three entry criteria are met:
1. nginx serves the dashboard and proxies `/api` with buffering off and a 1 h read timeout; CORS stays off
   ([ADR-0009](../adr/0009-compose-stack-and-observability.md)).
2. The dashboard image runs `npm test` and `npm run build`.
3. `perf/k6/browser-smoke.js` runs the COMPLETED and PARTIAL flows against the composed stack.

Also delivered: `docker compose up --build` with health checks and limits, the spec §14 metrics and correlated
JSON logs, optional Prometheus and Grafana, and the k6 scenarios with measured results in
[perf/README.md](../../perf/README.md). Phase 6 (Kubernetes manifests) remains.
