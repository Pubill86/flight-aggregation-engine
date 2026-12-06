# Architecture trade-offs

Why the engine is built the way it is, and what each choice costs. This document collects the reasoning that is
spread over the ADRs, the configuration and the code, and puts numbers on it. Decisions themselves live in the
ADRs ([`docs/adr/`](../adr/)); current limitations are listed in
[limitations-and-trade-offs.md](../../delivery-files/limitations-and-trade-offs.md); tables, topics, keys and API
contracts are drawn in [data-model.md](data-model.md).

## 1. Requirements and the decisions they drove

| Requirement (brief) | Main decisions | Evidence |
|---|---|---|
| Query 3 providers simultaneously; JSON, nested XML, CSV stream | One adapter per provider behind `FlightProviderPort`; parallel fan-out with a deadline; Gamma parsed as a line stream | `ProviderClients`, `AggregateFlightsService`, adapter contract tests |
| Deduplicate identical itineraries, pick the cheapest, add 5 % markup, drop dead legs | `ItineraryFingerprint` + `OfferGroupKey` (ADR-0002); one rounding step (ADR-0003); `ItineraryValidator` returns all violations (ADR-0006) | Domain tests (197) |
| 100,000 – 1,000,000 combinations a day | Kafka keyed by route; batch upserts; denormalized read model; keyset pagination | k6 at 1M rows: cold p95 53 ms, deep pages 30 ms ([perf/README.md](../../perf/README.md)) |
| Search API with origin, destination, max price, carrier; justify keyset | Composite index `(origin, destination, departure_date, final_amount, id)`; signed cursor (ADR-0004) | `PostgresAdaptersContractIT` walks every page |
| Real-time dashboard | Async job followed over SSE; offer changes from a transactional outbox (ADR-0008) | Vitest suite (66), browser smoke test |
| Domain isolated from frameworks | Maven modules + ArchUnit (ADR-0001) | Build fails on a forbidden import |
| Latency 100–5000 ms and HTTP 500s must not fail the aggregation | Per-attempt timeout, one retry, circuit breaker, bulkhead, overall deadline, `PARTIAL` jobs (ADR-0007) | k6: 30 % provider errors, 0 failed jobs |
| `docker compose up --build` | Health-ordered Compose stack, nginx in front (ADR-0009) | Stack boots with one command |

## 2. Interface contracts and SOLID

### 2.1 How the ports are shaped

The application layer owns every port (`application/.../port/in` and `port/out`); infrastructure implements them.
The properties of each contract were chosen for one of four reasons: to express a business invariant in the type,
to keep a guarantee that the caller relies on, to keep the adapter replaceable, or to keep failure handling where
it belongs.

| Contract | Chosen properties | Why |
|---|---|---|
| `FlightProviderPort` | `id()`, `search(ProviderQuery) : CompletableFuture<ProviderResponse>`; cancelling the future must abort the HTTP call | The fan-out needs non-blocking calls and a deadline. A JDK future keeps Reactor inside the adapter (one concurrency model per layer). Cancellation is in the contract so a timed-out call releases its connection |
| `ProviderResponse` | `offers` + `malformedRecords` count | Bad provider data is a business fact, not an exception: the job reports it and the batch still carries the valid offers |
| `OfferBatch` (event payload) | `eventId`, `jobId`, `provider`, `route`, `correlationId`, `fetchedAt`, `offers`; every offer on `route`, of `provider` | The batch is one provider's **complete** answer for one route, which makes withdrawal and stale-batch rejection possible. `eventId` drives idempotency; `fetchedAt` drives the snapshot high-water mark |
| `SearchFlightsQuery` | Raw strings and numbers, validated by the use case | All field errors are collected and returned in one 400, with the same messages for REST and any other caller |
| `SearchPage` | `items`, opaque `nextCursor`, `fromCache` | Clients never build or decode cursors; the cursor carries a filter hash and an HMAC, so it cannot be reused with other filters |
| `IdempotencyGuard` | `tryAcquire(key, ttl)` → `ACQUIRED / IN_PROGRESS / ALREADY_COMPLETED`, `complete`, `release` | Three outcomes because "someone else is working on it" must be retried without counting as a failure. TTLs are passed in, so policy stays in the application |
| `ProcessedEventRepository.record` | Must fail on a duplicate id (unique constraint) | Closes the window where a Redis reservation expires mid-transaction: the second commit rolls back |
| `UnitOfWork.inTransaction(Supplier)` | READ COMMITTED is part of the contract | Reads after a group lock must see the previous holder's commit; REPEATABLE READ would bring back the lost update |
| `ProviderOfferRepository` | `lockGroups`, then `*Locked` methods that delete by key, full predicate and locked group, returning the rows actually changed | Encodes the write invariant of ADR-0005: a row changes only under its group's lock. The method names make an unlocked write visible in review |
| `AggregationJobRepository.saveIfUnfinished` | Compare-and-set on `PENDING/RUNNING` | The executor and the abandoned-job sweeper may both finish a job; the first write wins without a lock |
| `SearchCachePort` | `lookup(key)` (page and generation), `put(key, page, ttl, generation)`, `evictRoutes(routes)` | Eviction is expressed by route (business intent), not by key pattern, so the Redis adapter can use generation counters instead of `SCAN` |
| `OfferChangeNotifier.offersChanged(causationId, changes)` | Called inside the ingestion transaction | The implementation writes outbox rows, so events can never contradict committed data |
| `RatesVersionStore.raiseTo(version)` | Monotonic | An instance with an older configuration cannot undo a reprice |
| `ListAirportsUseCase`, `ListCarriersUseCase` | One read-only method each; empty means unrestricted | Clients can check codes before a request; the server stays the authority |

### 2.2 SOLID, principle by principle

- **Single responsibility.** One input port per use case: `SearchFlightsUseCase` and `GetFlightOfferUseCase` are
  separate even though one service implements both. Validation (`ItineraryValidator`), pricing (`PricingService`)
  and selection (`FlightAggregationService`) are separate domain services. Metrics are recorded by decorators
  (`MeteredIngestFlightsUseCase`, `MeteredSearchCache`), not inside use cases.
- **Open/closed.** A new provider is a new adapter plus a `ResponseReader`; nothing in the application changes.
  The pipeline swaps between Kafka and in-process by configuration (`flights.pipeline.mode`) behind
  `RawOfferPublisher`. Observability wraps ports instead of editing them.
- **Liskov substitution.** Every output port has an abstract contract test in `application/.../contract`
  (`FlightOfferRepositoryContract`, `IdempotencyGuardContract`, `SearchCachePortContract`, …). The same suite runs
  against the in-memory fakes (`InMemoryAdaptersContractTest`) and the real adapters (`PostgresAdaptersContractIT`,
  `RedisAdaptersIT`), so a fake cannot drift from the production behavior the use-case tests rely on.
- **Interface segregation.** Ports are narrow where callers differ: `ProviderSnapshotRepository` has two methods,
  `RatesVersionStore` one, the code lists one each. The REST layer depends on input ports only.
- **Dependency inversion.** The application defines what it needs; `domain` has no dependencies at all, and
  `application` depends on `domain` only. Maven enforces this at compile time and ArchUnit at test time,
  including a rule that adapters use ports and never the services behind them.

### 2.3 Where the contracts compromise

| Compromise | Why it was accepted | Cost |
|---|---|---|
| `ProviderOfferRepository` is wide (12 methods) | Every writer must follow the same lock-then-write protocol; one port keeps the invariant in one place | Fakes and adapters are larger; the port mixes ingestion and maintenance needs |
| `MaintenanceUseCase` has five tasks | They share the scheduler, the advisory lock and the paging policy | Not one use case per port, unlike the rest |
| `AirportCatalog` and `CarrierCatalog` are injected as concrete classes | Pure in-memory policy built from configuration, no I/O | The pattern must not be copied for anything that needs I/O; that goes behind an output port |
| `CompletableFuture` in `FlightProviderPort` | JDK type, no framework leak | Ties the contract to one concurrency style |
| Old service constructors kept with unrestricted catalogs | Existing tests and callers keep working | Two constructors per service |

## 3. Kafka, PostgreSQL and Redis

Each store has one job, and correctness depends on PostgreSQL alone. Kafka moves work; Redis makes it cheaper.

```
providers ─► AggregateFlightsService ─► Kafka flight.raw ─► ingestion (one PostgreSQL transaction)
                                                             ├─ read model + outbox (PostgreSQL)
                                                             └─ after commit: Redis guard complete, cache eviction
             OutboxRelay ─► Kafka flight.aggregated ─► SSE on every instance
```

### 3.1 Kafka: buffer and fan-out, not the system of record

| Choice | Value | Benefit | Cost |
|---|---|---|---|
| Two topics instead of the specification's five (ADR-0005) | `flight.raw`, `flight.aggregated` (+ `flight.raw.dlq`) | Normalization happens in the adapter and validation is an in-memory function; fewer hops, serializations and failure modes | No intermediate topic to inspect or replay between steps |
| Key raw batches by route | `origin-destination-date` | Batches for one route are applied serially by one consumer, so lock contention is rare | A hot route stays on one partition; locks remain the correctness mechanism |
| Partitions and consumers | 6 partitions, 3 consumers per instance | Sized for a burst of a whole day in 10 minutes (~1.7k msg/s); room to scale to 6 consumers | More partitions than one instance uses |
| Producer | `acks=all`, idempotent, zstd, `linger.ms=5`, 16 MiB records | No duplicates from producer retries; batches compress well | A publish is not atomic with the job record: a failed publish marks that provider `FAILED` |
| Consumer | Manual ack after the use case, `max-poll-records=50`, `max.poll.interval.ms=300000` | At-least-once delivery; duplicates absorbed by idempotency | Each batch pays the guard and a durable check |
| No Kafka transactions | Outbox + idempotent consumers instead | Kafka transactions cannot make Kafka, PostgreSQL and Redis atomic; the outbox can | Events lag the commit by one relay cycle (500 ms) |
| Retention | raw 7 d, DLQ 14 d, aggregated 3 d | A DLQ record can be replayed after a fix; `processed_event` (15 d) outlives both | Disk on the broker |
| `in-process` mode | No broker | Fast tests and local runs | Live offer changes reach only the relaying instance |

**Why not a queue (RabbitMQ) or a database queue?** Partitioned ordering by route, replay from an offset, and the
consumer-lag metric are exactly what ingestion needs. A table queue would put polling load on the same
PostgreSQL that serves searches.

### 3.2 PostgreSQL: source of truth and arbiter

| Choice | Benefit | Cost |
|---|---|---|
| One ingestion transaction decides the read model: snapshot mark, group locks, validate, deduplicate, price, write, outbox | One place to reason about consistency; withdrawn and expired quotes cannot come back | Every batch locks its groups and re-reads their stored quotes |
| Pessimistic per-group advisory locks (`pg_advisory_xact_lock`, sorted), READ COMMITTED, `lock_timeout` 5 s | No lost update when two providers quote the same group concurrently | Lock waits; a rare deadlock is retried (classified transient) |
| Rejected: SERIALIZABLE | – | Retry storms under burst load |
| Two-level model: `provider_offer` (every quote) and `flight_offer` (the winner per group) | Re-aggregation and repricing start from base prices; search reads one row per offer | Two tables to keep in step, inside one transaction |
| Denormalized `flight_offer` with search columns + `jsonb` payload | One index range scan per page, no joins | Columns must be written with the payload |
| Keyset index `(origin, destination, departure_date, final_amount, id)`; GIN on `carriers` | Page cost independent of depth | Searches without a full route cannot use the route prefix |
| Transactional outbox (`outbox_event`), relay under an advisory lock | Change events in commit order, never ahead of the data | One active relay; a failover may re-send a few events |
| Single instance, Hikari pool 20 | Simple local topology | No read replica or failover in the stack |

### 3.3 Redis: optional accelerator

| Choice | Value | Benefit | Cost |
|---|---|---|---|
| Search cache, cache-aside | TTL 60 s | Cached search p95 7 ms at 1M rows | A page read before an eviction is not cached (generation check at `put`); a page cached just before a commit is served until the eviction lands |
| Eviction by generation counter per route prefix + wildcard | Counters live 1 day; pages at most 12 h | Eviction is O(changed routes), independent of key count; no `SCAN` | Every change drops all wildcard pages; counters must never be evicted |
| Idempotency guard in front of `processed_event` | Reservation 5 min, completed 24 h | Duplicates rejected without a database round trip | Two layers to reason about |
| Fail open | Command timeout 500 ms, connect 1 s | A Redis outage slows the engine but never stops it: searches go to PostgreSQL, ingestion relies on `processed_event` | Load shifts to PostgreSQL during the outage |
| `noeviction`, no persistence, 192 MB | – | Counters and reservations are never silently dropped | Redis rejects writes when full instead of evicting; Redis Cluster not supported (Lua builds keys from arguments) |

### 3.4 What happens when a store fails

| Failure | Behavior |
|---|---|
| Kafka down | Aggregation jobs mark providers `FAILED` after the 10 s send timeout; searches keep working on stored offers |
| PostgreSQL down | Ingestion retries without limit (transient), partitions wait; searches fail with 5xx, cached pages may still be served |
| Redis down | Cache misses go to PostgreSQL; the guard is treated as `ACQUIRED` and the durable check decides |
| One provider down | Circuit opens after 50 % failures; jobs end `PARTIAL`; its quotes expire after 6 h |

## 4. Resilience strategies and their values

### 4.1 Provider calls

The provider budget is checked at startup: `perAttemptTimeout × maxAttempts + retryBackoff × (maxAttempts − 1) ≤
deadline`. A configuration that could start a retry the job will never wait for fails to boot.

| Mechanism | Value | Why this value | Trade-off |
|---|---|---|---|
| Per-attempt timeout | 5.5 s | The slowest documented answer (5000 ms) plus 500 ms for connection, transfer and parsing; at 5 s, answers near 5000 ms were cut off on both attempts | A hung provider costs up to 5.5 s per attempt |
| Attempts | 2 (one retry) on 5xx, timeout, I/O error; never on 4xx or an unusable body | With a 10 % error rate, one retry brings a failed call down to ~1 % | A second slow attempt doubles worst-case latency |
| Retry back-off | 500 ms fixed | Long enough to skip a momentary blip, short enough to fit the budget | No jitter: synchronized retries are possible across jobs |
| Fan-out deadline | 12 s (5.5 s × 2 + 0.5 s = 11.5 s ≤ 12 s) | Lets a slow but healthy provider answer and retry once | A job can take 12 s; it is async, so no request waits |
| Connect timeout | 1 s | A refused or unroutable host fails fast | – |
| Circuit breaker | 50 % failure rate, window 20 calls, minimum 10, open 30 s, 2 half-open probes | Opens only on a sustained failure, not on two bad calls; 30 s gives a restarting provider time | While open, a recovered provider is skipped until the probe |
| Bulkhead | 100 concurrent calls per provider, no waiting | One slow provider cannot absorb all connections | Bursts beyond 100 fail that provider for the job |
| Body cap | 16 MiB; Gamma streamed line by line | Memory stays bounded | A larger answer fails the provider |
| Cancellation | Future cancelled at the deadline disposes the HTTP exchange | No work continues for an answer nobody waits for | – |
| Partial results | `COMPLETED / PARTIAL / FAILED` per job, outcome per provider | The brief's "must not fail entirely if one provider drops out" | The client must handle `PARTIAL` |

### 4.2 Jobs and capacity

| Mechanism | Value | Why | Trade-off |
|---|---|---|---|
| Aggregation executor | 8 threads, queue 100, abort policy | Bounded work; overload is explicit | Beyond the queue, `POST /aggregation/search` gets 503 `capacity-exhausted` |
| Abandoned-job sweeper | Fails jobs unfinished 228 s after creation: the longest queue wait (13 rounds of 8 jobs at the 12 s deadline) + their own run + 60 s | A crashed instance never leaves a job `RUNNING` forever; a queued job is never failed while it waits | A job lost by a crash is reported only after 228 s |
| Compare-and-set on job status | `saveIfUnfinished` | The sweeper and a late executor cannot overwrite each other | – |

### 4.3 Pipeline

| Mechanism | Value | Why | Trade-off |
|---|---|---|---|
| Error classes | Non-retryable → DLQ at once; transient → retry without limit; other → 3 retries then DLQ | A database outage must not drain the topic into the DLQ; a bad record must not block its partition | A persistent transient error stalls its partition (lag is charted; no alert rule yet) |
| Back-off | 1 s doubling to 30 s; `retryMax` must stay below 4 min | Stays well under `max.poll.interval.ms` (5 min), so the consumer keeps its partitions | Recovery after an outage can take up to 30 s |
| `IN_PROGRESS` | `nack(1 s)`, not counted as a failure | Another consumer holds the reservation; ends at the latest when the 5 min reservation expires | A rebalance during processing delays the record |
| Lock timeout | 5 s | Bounds a stuck transaction; maintenance pages (100 groups) hold locks well below it | Contended groups are retried |
| Producer timeouts | delivery 10 s, request 5 s | A broker outage fails the provider in the job, not the whole engine | – |
| Snapshot high-water mark + per-quote `fetched_at` guard | – | Replays and late batches cannot resurrect withdrawn quotes | An erroneous empty answer withdraws valid quotes (open risk) |

### 4.4 TTLs and retention

| Item | Value | Reasoning |
|---|---|---|
| Search page | 60 s (ADR range 30–120 s) | Bounds staleness if an eviction is lost (Redis outage); cache hit rate stays high on popular routes |
| Cache generation counter | 1 day; pages at most half of it | A counter that expired and restarted can never expose an old page |
| Guard reservation | 5 min | Longer than the longest expected ingestion transaction |
| Guard completed marker | 24 h | Covers redeliveries and short replays without a database read |
| Quote max age | 6 h | A failing provider stops influencing prices after 6 h; older batches are `STALE` |
| `processed_event` | 15 days | Longer than raw (7 d) and DLQ (14 d) retention |
| Sent outbox rows | 1 day | Relay order needs only recent rows |
| Finished jobs | 7 days | Enough for status look-ups and debugging |

### 4.5 Live updates

| Mechanism | Value | Why |
|---|---|---|
| Max open streams | 1,000 per instance, then 503 with `Retry-After` | Connections, not threads, are the limit on virtual threads |
| Buffer per stream | 100 events, then disconnect | A slow client never stalls the relay or a consumer |
| Heartbeat / timeout / retry | 15 s / 30 min / 3 s | Proxies keep idle streams; clients reconnect and re-query |
| Job stream polling | every 2 s | Job events exist only on the instance running the job; polling lets any instance follow it |

### 4.6 What was not added

- **Rate limiting** of the public API: no authentication yet, so there is no client identity to limit by.
- **Hedged requests** to providers: would double provider load for a tail that the deadline already bounds.
- **Anomaly check on empty answers**: proposed in ADR-0005 (treat an empty answer on a previously busy route as a
  failure); not implemented.
- **Alert rules**: lag, retries and circuit states are exported and charted, but no alerts are defined.

## 5. Performance, functional and data-modeling trade-offs

### 5.1 Performance

| Decision | Benefit | Cost |
|---|---|---|
| Keyset pagination (ADR-0004) | Page cost O(log N + n) at any depth; last pages of a 50,000-offer route in 16 ms | No jump to page *p*; pages are not from one snapshot |
| Write only materially changed offers (price, winner, competitor count) | Identical re-quotes cause no writes, no events and no cache churn | A comparison per offer on every batch |
| Batch upserts, route-keyed partitions | ~108 offers/s sustained in the aggregation run (about 9M a day) | Hot routes concentrate on one partition |
| Spring MVC on virtual threads instead of WebFlux | Blocking use cases stay simple; idle SSE streams hold no thread | One instance tops out at about 280 searches/s on 2 vCPU; more needs more instances |
| Asynchronous aggregation jobs | No HTTP request waits up to 12 s for providers | Clients follow a job, then search |
| Generation-based cache eviction | Eviction cost independent of the keyspace | Wildcard searches are rarely cached under write load |
| Cold database | – | Right after a PostgreSQL restart, cold p95 rose to 3.8 s until buffers warmed |

### 5.2 Functional

| Decision | Benefit | Cost |
|---|---|---|
| Fingerprint from carrier, flight number, airports and UTC departure per leg; arrival excluded | Providers that disagree by minutes on arrival still merge | Two offers that differ only in arrival are merged |
| Group key includes fare attributes (cabin, bags, refundable) | An economy fare never hides a business fare | More groups per journey |
| One selling currency (EUR), rates from configuration | Price filter and sort work on one indexed column | Rates are not live; a change needs `rates-version` and a reprice |
| One rounding step, `HALF_UP` | Base + markup = final, to the cent | Small statistical bias compared with `HALF_EVEN` |
| Snapshot replacement per provider and route | Withdrawn quotes disappear | An empty answer by mistake withdraws valid quotes |
| Prices up to 6 h old | Search keeps working while a provider is down | A displayed price may be stale |
| Configured airport and carrier lists | Unknown codes get a clear 400; the dashboard checks while typing | Adding a provider destination needs a configuration change |
| Exact departure date | Uses the route prefix of the index | No date-range search |

### 5.3 Data modeling

| Decision | Benefit | Cost |
|---|---|---|
| `flight_offer.id` derived from the group key (v8 UUID) | Deterministic: the same group always has the same id across replays and instances | The id changes if the fingerprint version changes |
| `(final_amount, id)` as sort key with `id` tie-breaker | No row lost among equal prices | Two-column cursor |
| `processed_event` with a unique key | Durable idempotency, independent of Redis | One insert per batch |
| `provider_route_snapshot` high-water mark | Rejects whole stale batches with one statement | One more table and lock per batch |
| `rates_version` per offer, keyset reprice on the primary key | Repricing resumes after a crash and never repeats a page | Seeded rows without quotes are removed on a rates change |
| Partial indexes on unsent outbox rows and unfinished jobs | Relay and sweeper scans stay small | – |
| Money as decimal strings in JSON | Clients never lose cents | Clients parse a string to do arithmetic |

## 6. Where to revisit

- **Empty-answer anomaly check** before withdrawal (open risk in ADR-0005).
- **Alerts** on consumer lag per partition, DLQ rate and open circuits (signals already exported).
- **Authentication**, then rate limiting and the admin replay endpoint on by default.
- **Read replicas or partitioning** of `flight_offer` if search traffic grows beyond a few instances.
- **Live exchange rates** with automatic `rates-version` bumps.
- **Reference data in a table** if provider coverage changes often enough that configuration becomes a burden.
