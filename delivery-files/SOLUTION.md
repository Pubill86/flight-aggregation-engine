# SOLUTION

OTA Flight Aggregation & Cache Optimization System. This document answers the
delivery expectations of the [brief](../docs/requirements/assignment-brief.md).
Each section is a summary that links to a file with the details.

| Expectation | Details |
|-------------|---------|
| Architectural decisions and AI tools | [architecture-decisions-and-ai-tools.md](architecture-decisions-and-ai-tools.md) |
| Data modeling and pagination up to 1,000,000 rows | [data-modeling-and-pagination.md](data-modeling-and-pagination.md) |
| System limitations and trade-offs | [limitations-and-trade-offs.md](limitations-and-trade-offs.md) |

## Solution overview

```
providers (Alpha JSON, Beta XML, Gamma CSV)
   │  parallel fan-out, 12 s deadline, timeout + retry + circuit breaker + bulkhead per provider
   ▼
AggregateFlightsService ─► flight.raw (Kafka, key = route)
   ▼
IngestFlightsService: one PostgreSQL transaction per batch
   validate → fingerprint and group → convert currency → cheapest offer → markup → upsert → outbox
   ▼
flight_offer (read model) ◄── SearchFlightsService (keyset pages, Redis cache-aside)
   ▲ REST /api/v1 (OpenAPI, problem+json) and SSE: job progress, live offer changes
   │
outbox ─► flight.aggregated (cache eviction, live offer changes over SSE)
```

`docker compose up --build` runs the whole stack: PostgreSQL, Redis, Kafka, one
container per mock provider, the engine, and nginx serving the dashboard with
`/api` on the same origin (http://localhost:3000). An `observability` profile adds
Prometheus and Grafana.

| Module | Content |
|--------|---------|
| `domain` | Business rules in plain Java with no dependencies: validation, fingerprinting, deduplication, pricing, search criteria |
| `application` | Use cases (aggregate, ingest, search, maintenance), ports, cursor codec |
| `infrastructure` | Spring Boot application: REST API and SSE, provider adapters, Kafka, Redis, PostgreSQL and Flyway, scheduling |
| `mock-providers` | The three providers, with configurable latency (100–5000 ms), errors and malformed data |
| `frontend` | React + TypeScript dashboard: search, filters, results with the cheapest-offer badges, job progress, provider health, live updates |

How the brief's requirements are met:

| Requirement | Solution |
|-------------|----------|
| Query the 3 providers simultaneously | Parallel fan-out under one deadline; each adapter parses its own format into domain `ProviderOffer`s |
| Identical itineraries across providers | `ItineraryFingerprint` from carrier, flight number, airports and UTC departure of every leg |
| Cheapest option, 5% markup | Deterministic cheapest selection per group; `PricingService` applies the markup once (`flights.markup-rate: 0.05`) |
| Dead legs and invalid connections | `ItineraryValidator` reports violations (duration, broken chain, minimum connection time, layover, cycles, leg count) |
| 100k–1M combinations a day | Kafka buffering, batch upserts, keyset pagination on a covering index, Redis cache |
| Filters and pagination | `GET /api/v1/flights/search`: origin, destination, date, max price, carrier; keyset pagination with a signed cursor |
| Real-time updates | SSE streams for job progress (partial results named per provider) and live price changes |
| Frontend dashboard | React + TypeScript in `frontend/`: API calls separated from the UI; partial-results banner and provider health; live updates over SSE |
| Domain isolation | `domain` module with no dependencies, enforced by the POM and by ArchUnit |
| Resiliency | A slow or failing provider yields a `PARTIAL` job; the others are kept. With 30 % provider errors under load, 0 of 120 jobs failed |
| Dockerization | `docker compose up --build`: health-ordered start-up, resource limits, one origin for the dashboard and the API ([ADR-0009](../docs/adr/0009-compose-stack-and-observability.md)) |
| Observability | Provider latency and errors, circuit states, retries, consumer lag, dead letters, cache hit ratio, query latency, ingestion counters; JSON logs with correlation ids |

## Architectural decisions

Sixteen decisions are recorded, most with an ADR in [`docs/adr/`](../docs/adr/).
The main ones:

- Maven modules enforce the clean architecture.
- Two identity keys: one for the journey (fingerprint), one for deduplication
  (fingerprint + fare).
- One selling currency, with markup and rounding applied exactly once.
- A simplified two-topic Kafka pipeline. The cheapest offer is recomputed from
  PostgreSQL in one transaction, and changes leave through a transactional outbox.
- Idempotent ingestion through a Redis guard and a durable `processed_event` table.

Full list: [architecture-decisions-and-ai-tools.md](architecture-decisions-and-ai-tools.md#architectural-decisions).

## AI tools

The code was written by a team of eight Claude Code subagents, orchestrated by a
Claude Code session:

- Each agent has its own role prompt, tools and model.
- An evidence-based quorum protocol governs every architecture decision, contract
  change and phase gate.
- The reviewing agents are read-only, and an open HIGH finding vetoes approval.
  Four of fifteen votes were vetoed and fixed before approval.

Details: [architecture-decisions-and-ai-tools.md](architecture-decisions-and-ai-tools.md#ai-tools).

## Data modeling and pagination

- The write model `provider_offer` holds one row per provider quote. The read
  model `flight_offer` holds one row per offer group, with denormalized search
  columns and a `jsonb` aggregate.
- Search uses keyset pagination on `(final_amount, id)`, backed by the index
  `(origin, destination, departure_date, final_amount, id)`. Page cost is
  O(log N + page size) at any depth, compared with O(offset + page size) for
  `OFFSET`.
- Page size is capped at 100. Cursors are HMAC-signed and bound to their filters.

Details: [data-modeling-and-pagination.md](data-modeling-and-pagination.md). Tables, topics, Redis keys
and API contracts, with diagrams: [data-model.md](../docs/architecture/data-model.md).

## Limitations and trade-offs

- The API has no authentication. Kubernetes manifests (Phase 6, optional) are
  not delivered.
- Pages are not taken from one snapshot, and there is no jump to page *p*.
- Prices can be up to 6 h old.
- Search at 1M rows was measured on one laptop with a warm database (cold search
  p95 53 ms at 160 searches/s); the Compose stack is a local topology with one
  broker and no replication.

Details: [limitations-and-trade-offs.md](limitations-and-trade-offs.md). Reasoning behind the trade-offs, with
configuration values: [architecture-trade-offs.md](../docs/architecture/architecture-trade-offs.md).

## Tests

```
mvn -q verify    # 579 tests: unit tests, plus Testcontainers integration tests (Docker required)
cd frontend && npm test   # 66 dashboard tests (Vitest, Testing Library)
```

| Level | Examples |
|-------|----------|
| Unit | Domain rules (base and failure case per rule), use cases against in-memory fakes |
| Contract | The same port contract suites run against the in-memory fakes and against PostgreSQL and Redis |
| Integration | Provider adapters over HTTP, Kafka error handling and DLQ, query plans at 200k rows, REST controllers (MockMvc) and SSE streams |
| System | The whole engine on PostgreSQL, Redis and Kafka, in both pipeline modes, including consumer restart and large batches; the REST API and SSE over real HTTP |
| Dashboard | Hooks and components against a faked `fetch` and `EventSource`: job follow-up and polling fallback, partial results, cursor paging and restart, live price changes |
| Browser smoke | k6 browser against the composed stack: a COMPLETED search with offers, and a PARTIAL one with the banner while Gamma fails |
| Performance | k6 at 100k and 1M offers: concurrent and cached searches, deep pagination, failing providers; duplicate replay with consumer lag. Targets and results in [perf/README.md](../perf/README.md) |

Setup and configuration: [README.md](../README.md).
