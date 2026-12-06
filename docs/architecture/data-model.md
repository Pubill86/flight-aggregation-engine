# Data model and interface contracts

The data model of the flight-aggregation-engine is spread over PostgreSQL, Kafka and Redis. This document covers
what each store holds, why it holds it and how the stores connect. The last part covers the contracts at the
system's edges: REST, SSE, Kafka messages and providers.

Authoritative sources:
- Schema: `infrastructure/src/main/resources/db/migration/V1__read_model.sql` and `V2__outbox.sql`.
- REST and SSE: [ADR-0008](../adr/0008-rest-api-and-sse.md).
- Provider formats: [docs/providers/README.md](../providers/README.md).
- Pagination at 1M rows: [data-modeling-and-pagination.md](../../delivery-files/data-modeling-and-pagination.md).

## 1. Main concepts

| Concept | Definition | Where it lives |
|---|---|---|
| **Provider quote** | One offer as a provider returned it: legs, fare and base price in the provider's currency | `provider_offer`; `flight.raw` messages |
| **Fingerprint** | SHA-256 of carrier, flight number, airports and UTC departure of every leg. It identifies the journey, regardless of provider and price (ADR-0002) | `provider_offer.fingerprint` |
| **Offer group** | Fingerprint + fare (cabin, checked bags, refundable): the unit of deduplication. Its id is a UUID derived from the group key, so the same group always gets the same id | `provider_offer.group_id` = `flight_offer.id` |
| **Flight offer** | The cheapest quote of a group, converted to EUR, plus 5% markup, rounded once (ADR-0003). This is what search returns | `flight_offer` |
| **Route** | Origin + destination + departure date (local at the origin). It is the Kafka key and the cache prefix | Route columns, Kafka key `MAD-JFK-2027-01-15`, Redis prefix |
| **Offer batch** | All quotes of one provider for one route from one job. It replaces that provider's earlier quotes for the route (snapshot) | `flight.raw` message, `eventId` |
| **Offer change** | `CREATED`, `UPDATED` or `REMOVED` on a flight offer | `outbox_event`, `flight.aggregated`, SSE `offer-change` |
| **Aggregation job** | One request to query the three providers for a route | `aggregation_job`, SSE `job` |

## 2. End-to-end data flow

```mermaid
flowchart LR
    client([Client / dashboard])
    subgraph Engine
        agg[AggregateFlightsService]
        ing[IngestFlightsService]
        search[SearchFlightsService]
        relay[OutboxRelay]
        sse[SSE streams]
    end
    providers[[Alpha JSON / Beta XML / Gamma CSV]]
    raw[(Kafka flight.raw)]
    dlq[(Kafka flight.raw.dlq)]
    aggt[(Kafka flight.aggregated)]
    pg[(PostgreSQL)]
    redis[(Redis)]

    client -- POST /aggregation/search --> agg
    agg -- parallel fan-out --> providers
    agg -- job rows --> pg
    agg -- OfferBatch per provider --> raw
    raw --> ing
    ing -- poison / non-retryable --> dlq
    ing -- idem:v1 guard --> redis
    ing -- one transaction --> pg
    ing -- "after commit: INCR searchgen:v1" --> redis
    pg -- outbox_event --> relay
    relay --> aggt
    aggt -- OfferChangedEvent --> sse
    client -- GET /flights/search --> search
    search -- cache-aside --> redis
    search -- keyset query --> pg
    sse -- job / offer-change --> client
```

## 3. PostgreSQL

### Entity-relationship diagram

The schema declares no foreign keys. Shared keys link the tables, and the single ingestion transaction keeps
them consistent. The dashed lines below are logical links.

```mermaid
erDiagram
    provider_offer }o..|| flight_offer : "group_id = id (cheapest quote wins)"
    provider_offer }o..|| provider_route_snapshot : "provider + route"
    flight_offer ||..o{ outbox_event : "offer_id"
    processed_event ||..o{ outbox_event : "event_id = causation_id"
    rates_version ||..o{ flight_offer : "version > rates_version means reprice"

    provider_offer {
        varchar provider PK
        varchar provider_offer_id PK
        uuid group_id "offer group, = flight_offer.id"
        char64 fingerprint "journey identity"
        varchar cabin
        int checked_bags
        bool refundable
        char3 origin
        char3 destination
        date departure_date
        timestamptz first_departure
        jsonb legs "ISO times with offsets"
        numeric base_amount
        char3 base_currency
        timestamptz fetched_at "expires after 6 h"
    }
    flight_offer {
        uuid id PK "derived from the group key"
        char3 origin
        char3 destination
        date departure_date
        timestamptz first_departure
        numeric final_amount "EUR, markup included"
        char3 final_currency
        text_array carriers "GIN index"
        bigint rates_version
        jsonb payload "selected, basePrice, markup, finalPrice, offerCount"
        timestamptz updated_at
    }
    provider_route_snapshot {
        varchar provider PK
        char3 origin PK
        char3 destination PK
        date departure_date PK
        timestamptz fetched_at "high-water mark"
    }
    processed_event {
        uuid event_id PK "OfferBatch.eventId"
        timestamptz processed_at "kept 15 days"
    }
    outbox_event {
        bigserial id PK "relay order"
        uuid change_id UK
        uuid causation_id "the batch eventId"
        uuid offer_id
        jsonb payload "OfferChange v1"
        timestamptz created_at
        timestamptz sent_at "purged 1 day after"
    }
    aggregation_job {
        uuid id PK "jobId"
        char3 origin
        char3 destination
        date departure_date
        varchar status "PENDING..FAILED"
        jsonb outcomes "per provider"
        text failure_reason
        timestamptz created_at
        timestamptz completed_at "set iff final"
    }
    rates_version {
        smallint id PK "always 1"
        bigint version
    }
```

### Tables

The tables fall into three groups:

| Group | Tables | Purpose |
|---|---|---|
| Write model | `provider_offer`, `provider_route_snapshot` | Every live provider quote, and the newest batch time per provider and route |
| Read model | `flight_offer` | One priced row per offer group; the only table search reads |
| Bookkeeping | `processed_event`, `outbox_event`, `aggregation_job`, `rates_version` | Idempotency, change publication, job state, repricing |

| Table | One row per | Usage |
|---|---|---|
| `provider_offer` | Provider quote | Holds all live quotes of each group, so the cheapest one can be recomputed when any quote changes, is withdrawn or expires. A batch replaces its provider's quotes for the route |
| `provider_route_snapshot` | Provider + route | `fetched_at` of the newest batch applied. An older batch (a replay or a late delivery) is `STALE` and changes nothing |
| `flight_offer` | Offer group | The search read model. Filter and sort columns are copied out of the `jsonb` aggregate, so one indexed read returns a page with no joins |
| `processed_event` | Applied batch | Durable idempotency: the `eventId` is inserted in the same transaction as the data |
| `outbox_event` | Read-model change | Written in the ingestion transaction. A single relay sends the rows in `id` order to `flight.aggregated`, so no event contradicts committed data |
| `aggregation_job` | Aggregation request | Status and per-provider outcomes (`provider`, `status`, `offers`, `malformedRecords`, `latency`, `error`). The CHECK requires `completed_at` to be set exactly when the status is final |
| `rates_version` | Single row | The highest exchange-rates version configured. Rows of `flight_offer` with a lower version are repriced by maintenance |

### Indexes and what they serve

| Index | Serves |
|---|---|
| `flight_offer (origin, destination, departure_date, final_amount, id)` | Keyset search on a full route, in both directions, at any depth |
| `flight_offer (final_amount, id)` | Searches without a full route |
| `flight_offer USING gin (carriers)` | The carrier filter (`@>`) |
| `provider_offer (group_id)` | Recomputing a group's cheapest quote |
| `provider_offer (provider, origin, destination, departure_date)` | Snapshot replacement |
| `provider_offer (fetched_at)`, `(first_departure)` | Expiring old quotes and departed flights |
| `outbox_event (id) WHERE sent_at IS NULL` | The relay's next batch |
| `aggregation_job (created_at) WHERE completed_at IS NULL` | Failing abandoned jobs |

### Ingestion transaction

```mermaid
sequenceDiagram
    participant K as flight.raw
    participant I as IngestFlightsService
    participant R as Redis
    participant P as PostgreSQL
    K->>I: OfferBatch (eventId)
    I->>R: acquire idem:v1:<eventId>
    alt already done or in progress
        R-->>I: ALREADY_COMPLETED / IN_PROGRESS
        I-->>K: ack (duplicate) / retry later
    else acquired
        I->>P: processed_event has eventId? (yes = duplicate, ack)
        I->>P: BEGIN
        I->>P: advance provider_route_snapshot.fetched_at (first write, its row lock serializes the route)
        Note over I,P: older than the snapshot or 6 h, record processed_event, STALE, COMMIT
        I->>P: lock every affected group (ADR-0007)
        I->>P: withdraw this provider's quotes missing from the batch
        I->>P: recompute the cheapest quote per affected group_id
        I->>P: upsert valid provider_offer rows, delete invalid re-quotes
        I->>P: upsert or delete flight_offer + INSERT outbox_event per change
        I->>P: INSERT processed_event (eventId)
        I->>P: COMMIT
        I->>R: idem:v1:<eventId> = done (24 h)
        I->>R: INCR searchgen:v1 of the changed routes + wildcard (cache eviction)
        I-->>K: ack
    end
```

### Scheduled maintenance

| Job | Tables | Effect |
|---|---|---|
| Expire quotes | `provider_offer` → `flight_offer`, `outbox_event` | Quotes older than 6 h or already departed are deleted, and their groups recomputed |
| Reprice | `rates_version` → `flight_offer`, `outbox_event` | Groups priced with an older rates version are recomputed |
| Fail abandoned jobs | `aggregation_job` | Jobs unfinished 228 s after creation (longest queue wait + run + 60 s) become `FAILED` |
| Purge | `processed_event` (15 days), `aggregation_job` (finished, 7 days), `outbox_event` (sent, 1 day) | Bounded table growth |

## 4. Kafka

```mermaid
flowchart LR
    A[AggregateFlightsService] -- "key = route (MAD-JFK-2027-01-15)<br/>value = OfferBatch v1" --> RAW[(flight.raw<br/>6 partitions, 7 days)]
    RAW -- "group flights-ingestion<br/>3 consumers" --> I[IngestFlightsService]
    I -- "non-retryable failure<br/>(+ failure headers)" --> DLQ[(flight.raw.dlq<br/>14 days)]
    DLQ -. "POST /admin/dead-letters/replay" .-> RAW
    O[OutboxRelay] -- "key = offerId<br/>value = OfferChange v1" --> AGG[(flight.aggregated<br/>3 days)]
    AGG -- "every instance, assigned partitions,<br/>no commits" --> E[SSE offer-change streams]
```

- **Keys and ordering.** Batches are keyed by route, so one route's batches are applied in order by one consumer.
  Changes are keyed by offer id, so one offer's changes stay in order.
- **Retries** (ADR-0005). Transient infrastructure errors, such as a database outage, are retried without limit
  (1 s doubling to 30 s) and stall the partition. Malformed records go to the DLQ at once. Other errors get 3
  retries (4 deliveries), then go to the DLQ.
- **Size budget.** A record is at most 16 MiB, the same limit as a provider response body.
- **In-process mode.** With `flights.pipeline.mode=in-process` the same messages pass in memory and no broker is
  used.

### Messages

**`flight.raw`: `OfferBatch` v1**

```json
{
  "schemaVersion": 1,
  "eventId": "uuid, idempotency key",
  "jobId": "uuid or null",
  "provider": "mock-alpha",
  "correlationId": "the job id",
  "fetchedAt": "2026-12-05T10:15:30Z",
  "route": { "origin": "MAD", "destination": "JFK", "departureDate": "2027-01-15" },
  "offers": [{
    "provider": "mock-alpha", "providerOfferId": "A-123",
    "legs": [{ "carrier": "IB", "flightNumber": "6251", "origin": "MAD", "destination": "JFK",
               "departure": "2027-01-15T09:30+01:00", "arrival": "2027-01-15T12:05-05:00" }],
    "cabin": "ECONOMY", "checkedBags": 1, "refundable": false,
    "basePrice": { "amount": "412.30", "currency": "USD" }
  }]
}
```

**`flight.aggregated`: `OfferChange` v1**

```json
{
  "schemaVersion": 1,
  "changeId": "uuid, consumers de-duplicate on it",
  "causationId": "the OfferBatch eventId",
  "type": "CREATED | UPDATED | REMOVED",
  "offerId": "uuid = flight_offer.id",
  "firstDepartureAt": "2027-01-15T08:30:00Z",
  "route": { "origin": "MAD", "destination": "JFK", "departureDate": "2027-01-15" },
  "previousPrice": { "amount": "399.00", "currency": "EUR" },
  "newPrice": { "amount": "389.50", "currency": "EUR" }
}
```

`previousPrice` is absent on `CREATED`, and `newPrice` is absent on `REMOVED`.

**Headers**

| Header | Set on |
|---|---|
| `x-event-id`, `x-provider`, `x-correlation-id`, `x-schema-version` | `flight.raw` |
| `x-change-id` | `flight.aggregated` |
| `x-failure-class` (`NON_RETRYABLE`, …), `x-delivery-attempts`, `kafka_dlt-original-topic`, `kafka_dlt-original-offset`, `kafka_dlt-original-consumer-group`, `kafka_dlt-exception-fqcn` | `flight.raw.dlq` |

## 5. Redis

Redis is an optional fast path. Calls time out after 500 ms, and on any error the engine falls back to
PostgreSQL. Redis must run with `noeviction`, so the generation counters are never evicted.

```mermaid
flowchart TB
    subgraph SC["Search cache"]
        G1["searchgen:v1:search:v1:MAD:JFK:2027-01-15:<br/>counter N (1 day)"]
        G2["searchgen:v1:search:v1:*:<br/>wildcard counter (1 day)"]
        P1["search:v1:MAD:JFK:2027-01-15:&lt;filterHash&gt;:&lt;pageSize&gt;:&lt;cursor or first&gt;#gN<br/>page JSON (60 s)"]
        P2["search:v1:*:&lt;filterHash&gt;:&lt;pageSize&gt;:&lt;cursor or first&gt;#gN<br/>page JSON (60 s)"]
        G1 -- "N selects the live page" --> P1
        G2 --> P2
    end
    subgraph IG["Idempotency guard"]
        I1["idem:v1:&lt;eventId&gt;<br/>owner token (5 min) → 'done' (24 h)"]
    end
    CH["IngestFlightsService after commit,<br/>maintenance after repricing or expiry"] -- "INCR route counter + wildcard counter" --> G1
    CH --> G2
```

| Key | Value | TTL | Usage |
|---|---|---|---|
| `search:v1:<origin>:<destination>:<date>:<filterHash>:<pageSize>:<cursor or first>#g<N>` | Search page JSON | 60 s | Cache-aside for a full-route search |
| `search:v1:*:<filterHash>:<pageSize>:<cursor or first>#g<N>` | Search page JSON | 60 s | Searches without a full route |
| `searchgen:v1:<route prefix>` | Generation counter | 1 day | **Eviction.** After each commit that changes offers, ingestion (and maintenance) increments the changed routes' counters and the wildcard counter, so earlier pages become unreachable at O(changed routes) cost, with no `SCAN` |
| `idem:v1:<eventId>` | Owner token, then `done` | 5 min, then 24 h | Duplicate filter in front of `processed_event`. Lua scripts make acquire, complete and release atomic |

PostgreSQL remains the source of truth. Losing Redis costs latency, never correctness.

## 6. Interface contracts

The application layer defines the contracts as ports (`application/.../port/in` and `port/out`). The adapters in
`infrastructure` implement them.

```mermaid
flowchart LR
    subgraph IN["Inbound adapters"]
        REST[REST controllers]
        SSE[SSE streams]
        KL[Kafka listeners]
        SCH[Scheduler]
    end
    subgraph PI["Ports in (use cases)"]
        U1[AggregateFlightsUseCase]
        U2[SearchFlightsUseCase / GetFlightOfferUseCase]
        U5[ListAirportsUseCase / ListCarriersUseCase]
        U3[IngestFlightsUseCase]
        U4[MaintenanceUseCase]
    end
    subgraph PO["Ports out"]
        O1[FlightProviderPort]
        O2[RawOfferPublisher]
        O3[Repositories: provider offers, flight offers, snapshots, jobs, processed events, rates version]
        O4[SearchCachePort]
        O5[IdempotencyGuard]
        O6[OfferChangeNotifier, AggregationJobNotifier]
    end
    REST --> U1 & U2 & U5
    SSE --> U1
    KL --> U3
    SCH --> U4
    U1 --> O1 & O2 & O3
    U2 --> O3 & O4
    U3 --> O3 & O4 & O5 & O6
    U4 --> O3 & O4 & O6
```

### REST API (`/api/v1`)

Every error is `application/problem+json` (RFC 9457).

| Endpoint | Use case | Success | Errors |
|---|---|---|---|
| `POST /aggregation/search` | `AggregateFlightsUseCase.start` | 202 `Job`, `Location: /api/v1/aggregation/{jobId}` | 400; 503 `capacity-exhausted` with `Retry-After` and `jobId` |
| `GET /aggregation/{jobId}` | `AggregateFlightsUseCase.status` | 200 `Job` | 400, 404 |
| `GET /aggregation/{jobId}/events` | Job events | SSE `job` | 400, 404, 503 |
| `GET /flights/search` | `SearchFlightsUseCase` | 200 `SearchPage` | 400 (including `invalid-cursor`) |
| `GET /flights/{offerId}` | `GetFlightOfferUseCase` | 200 `FlightOffer` | 400, 404 |
| `GET /flights/changes` | Offer changes | SSE `offer-change` | 400, 503 |
| `GET /providers/health` | Circuit breakers | 200 `ProviderHealth[]` | – |
| `GET /airports` | `ListAirportsUseCase` | 200 `Airports` | – |
| `GET /carriers` | `ListCarriersUseCase` | 200 `Carriers` | – |
| `POST /admin/dead-letters/replay` | `DeadLetterReplayer` (off unless `ADMIN_ENABLED=true`) | 202 `Replay` | 400, 404, 503 |

**Request: `POST /aggregation/search`**

```json
{ "origin": "MAD", "destination": "JFK", "departureDate": "2027-01-15" }
```

Origin and destination are IATA codes listed by `GET /airports`, and must differ. The date must not be in the past.

**Query parameters: `GET /flights/search`** (all optional)

| Parameter | Rule |
|---|---|
| `origin`, `destination` | IATA airport code from `GET /airports`; otherwise 400 "is not a supported airport" |
| `departureDate` | ISO date |
| `maxPrice` | Positive, at most 1,000,000,000, at most 2 decimals (EUR) |
| `currency` | Must be `EUR` (the selling currency); only allowed with `maxPrice` |
| `carrier` | IATA airline code from `GET /carriers`; otherwise 400 "is not a supported carrier" |
| `sort` | `PRICE_ASC` (default) or `PRICE_DESC` |
| `pageSize` | 1–100, default 20 |
| `cursor` | The `nextCursor` of the previous page. It is HMAC-signed and valid only with the same filters |

### Representations

All money values are `{ "amount": "<decimal string>", "currency": "EUR" }`, so clients never lose cents. Times
are ISO-8601.

| Type | Fields |
|---|---|
| `SearchPage` | `items[]` (`FlightOffer`), `nextCursor` (`null` on the last page), `hasNext`, `fromCache` |
| `FlightOffer` | `id`, `origin`, `destination`, `departureDate`, `legs[]` (`carrier`, `flightNumber`, `origin`, `destination`, `departure`, `arrival`), `fare` (`cabin`, `checkedBags`, `refundable`), `provider` (winning quote), `basePrice`, `markup`, `finalPrice`, `offerCount` (quotes compared), `cheapestOfGroup` (always `true`) |
| `Job` | `jobId`, `status` (`PENDING`, `RUNNING`, `COMPLETED`, `PARTIAL`, `FAILED`), `partial`, `origin`, `destination`, `departureDate`, `providers[]`, `offersReceived`, `failureReason`, `createdAt`, `completedAt` |
| `Job.providers[]` | `provider`, `status` (`SUCCEEDED`, `FAILED`, `TIMED_OUT`), `offers`, `malformedRecords`, `latencyMs`, `errorCode` (`null`, `TIMEOUT` or `PROVIDER_ERROR`) |
| `ProviderHealth` | `provider`, `circuitState` (`CLOSED`, `OPEN`, `HALF_OPEN`, …), `available`, `failureRate`, `slowCallRate` (-1 until enough calls), `bufferedCalls`, `failedCalls` |
| `Replay` | Request `{ "partition": 0, "offset": 0 }`; response `{ partition, offset, eventId }` |
| `Airports` | `airports[]`: supported codes, sorted (`flights.airports`); empty when any code is accepted |
| `Carriers` | `carriers[]`: supported codes, sorted (`flights.carriers`); empty when any code is accepted |
| Problem | `type` (`/problems/invalid-request`, `invalid-cursor`, `not-found`, `capacity-exhausted`, `unavailable`, `internal-error`), `title`, `status`, `detail`, plus `errors` (field → message) or `jobId` |

How the representations map to the stores:

```mermaid
flowchart LR
    FO[(flight_offer)] -- "columns + payload" --> DTO1[FlightOffer]
    DTO1 --> SP[SearchPage]
    SP -. "cached as JSON" .-> RC[(Redis search:v1)]
    AJ[(aggregation_job)] --> J[Job]
    OE[(outbox_event)] -- "flight.aggregated" --> OC[SSE offer-change]
```

### Server-sent events

Each event has an `event:` name, an `id:` and JSON `data:`. A `:heartbeat` comment is sent every 15 s.
`Last-Event-ID` is not honored: after a reconnect the client re-reads the job or re-runs the search.

| Event | Stream | `id` | `data` |
|---|---|---|---|
| `job` | `/aggregation/{jobId}/events` | `<jobId>:<status>` | `Job`. The stream ends after the final status |
| `offer-change` | `/flights/changes?origin&destination&departureDate` | `changeId` (at-least-once delivery; de-duplicate on it) | `changeId`, `type`, `offerId`, `origin`, `destination`, `departureDate`, `firstDepartureAt`, `previousPrice`, `newPrice` |

### Provider contracts (outbound)

| Provider | Request | Response |
|---|---|---|
| Alpha | `GET /alpha/flights?from=MAD&to=JFK&date=2027-01-15` | JSON list |
| Beta | `GET /beta/availability?origin=MAD&destination=JFK&departureDate=2027-01-15` | Nested XML (OTA-style) |
| Gamma | `GET /gamma/search?o=MAD&d=JFK&dt=2027-01-15` | CSV, streamed |

Common rules for all three providers:
- Prices are base fares without markup.
- Times carry the airport's UTC offset.
- An HTTP 500 is retryable; a 400 is not.
- An empty list is a valid answer.

Each adapter parses its format into domain `ProviderOffer`s. A record that fails validation is counted as
malformed and is not raised as an error. Field-level formats are in [docs/providers/README.md](../providers/README.md).
