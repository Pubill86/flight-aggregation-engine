# ADR-0007: Application layer – use cases, ports, cursor codec and idempotent ingestion

- Status: Accepted (phase 2)
- Refines: spec §4 (Application Layer), §5–6 (idempotency), §10 (cursor), ADR-0004, ADR-0005

## Context
The application layer orchestrates the domain against infrastructure it must not
know. It has to (a) fan out to three unreliable providers with an overall deadline
and partial results, (b) ingest offers idempotently under at-least-once delivery,
and (c) serve keyset-paginated, cached searches with tamper-proof cursors.

## Decision

### Module
`application` depends on `domain` only (no Spring). Concurrency uses JDK
`CompletableFuture`/`Executor` (the brief's "Reactor for provider calls" stays
inside the WebClient adapters, which return `CompletableFuture`s – one concurrency
model per layer).

### Input ports (use cases)
| Port | Responsibility |
|------|----------------|
| `SearchFlightsUseCase` | validate query → criteria, decode cursor, cache-aside search, encode next cursor |
| `GetFlightOfferUseCase` | fetch one aggregated offer by `FlightOfferId` |
| `AggregateFlightsUseCase` | create an `AggregationJob`, fan out to all providers asynchronously, publish raw offer batches, track per-provider outcome |
| `IngestFlightsUseCase` | idempotently merge a batch with stored offers, re-aggregate affected groups, persist, notify |

### Output ports
`FlightProviderPort` (one per provider), `RawOfferPublisher`,
`ProviderOfferRepository`, `FlightOfferRepository`, `AggregationJobRepository`,
`ProcessedEventRepository`, `IdempotencyGuard`, `UnitOfWork`, `SearchCachePort`,
`OfferChangeNotifier` (outbox/SSE), plus the domain's `ExchangeRates`.

### Provider fan-out
All providers are called concurrently; the application waits until every call has
finished **or the overall deadline (default 12 s) expires**. Each provider gets an
outcome `SUCCEEDED | FAILED | TIMED_OUT` with offer count and latency. Job status:
`COMPLETED` (all succeeded), `PARTIAL` (≥ 1 succeeded), `FAILED` (none). Per-call
timeout/retry/circuit-breaker are the adapter's job (Resilience4j); the deadline is
the application's guarantee that one slow provider never holds a job (and its
executor thread) indefinitely.

**Time budget** (amended at the phase-2 gate). Aggregation is an asynchronous job,
so the deadline does not block a user request; it must instead let a slow but
healthy provider (latency up to 5000 ms) answer, and leave room for one retry:
`perAttemptTimeout × maxAttempts + backoff ≤ deadline`, i.e. by default
5.5 s × 2 + 0.5 s = 11.5 s ≤ 12 s. Adapters must propagate cancellation of the
returned future to the HTTP request (`FlightProviderPort` contract), so timed-out
calls release their connection.

### Idempotent ingestion (two-layer guard)
1. `IdempotencyGuard.tryAcquire(eventId, ttl)` (Redis `SET NX PX`, fast path):
   `ALREADY_COMPLETED` → `DUPLICATE`; `IN_PROGRESS` → `IN_PROGRESS` (the consumer
   retries later; nothing is acknowledged); `ACQUIRED` → continue.
2. `ProcessedEventRepository.exists(eventId)` (durable truth, PostgreSQL) → if
   present, `complete` the reservation and return `DUPLICATE`. This covers Redis
   having lost its keys.
3. Inside `UnitOfWork`: load stored offers of the affected groups, append the batch
   (last quote wins, ADR-0002 §4), run `FlightAggregationService`, upsert provider
   offers and flight offers, delete groups left without a valid offer, record the
   event as processed, write change notifications (outbox). Only offers that
   *materially* changed (final/base price, winner, competitor count) are written
   and notified, so identical re-quotes cause no writes and no cache churn.
4. After commit: `IdempotencyGuard.complete(eventId)`, evict affected cache routes.
5. On any failure: `IdempotencyGuard.release(eventId)` and rethrow – the reservation
   never outlives a failed transaction, so a retry can proceed immediately.

Correctness never depends on Redis: if the guard's keys are lost, step 2 and the
unique constraints still prevent duplicates, and re-aggregation is deterministic. If
Redis is **unreachable**, `tryAcquire` failing is treated as `ACQUIRED` and
`complete`/`release` failures are logged, so ingestion keeps running on the durable
check alone.

`ProcessedEventRepository.record` **must fail on a duplicate event id** (unique
constraint, never `ON CONFLICT DO NOTHING`). This closes the window where a
reservation expires mid-transaction and a redelivery also passes `exists`: the
second transaction to commit rolls back. The reservation TTL must exceed the
longest expected transaction; adapters should store an owner token so
`complete`/`release` never touch a reservation re-acquired by another consumer.

### Concurrent ingestion of the same group (amended at the phase-2 gate)
Batches from different providers for the same route are consumed in parallel
(`flight.raw` is keyed by `provider:batchId`). Without serialization, two
transactions each read the group's stored quotes without the other's uncommitted
quote, and the later commit persists a winner that ignores a cheaper fare (lost
update). Decision: **pessimistic per-group locks**.
- `ProviderOfferRepository.lockGroups(groups)` must be called inside the
  `UnitOfWork`; it holds exclusive, transaction-scoped, re-entrant locks
  (PostgreSQL `pg_advisory_xact_lock(hash(offerId))`, acquired in sorted order).
- `IngestFlightsService` locks the batch's groups **before reading any of them**,
  then, under lock, reads where the batch's quotes are currently stored and locks
  those previous groups too, repeating until the set is stable (a re-quote can move
  a quote between groups).
- The ingestion transaction runs at **READ COMMITTED** (`UnitOfWork` contract).
  Reads issued after the lock must see the previous holder's commit; under
  REPEATABLE READ the snapshot would be taken at the lock statement and the lost
  update would return.
- Lock waits are bounded (`SET LOCAL lock_timeout`, default 5 s): a timeout
  throws, rolls back and the event is redelivered, so one stuck transaction cannot
  stall a group indefinitely.
- A deadlock across those rounds is possible only for two batches that move quotes
  between the same groups in opposite directions. PostgreSQL detects it and aborts
  one transaction, which rolls back and is redelivered.
- Rejected alternatives: SERIALIZABLE isolation (retry storms under the burst
  sizing of ADR-0005), and keying `flight.raw` by route (works only while every
  writer goes through Kafka, and still needs locks for re-quotes that move groups).
- Verified in phase 3 by a Testcontainers test in which an Alpha batch and a Beta
  batch for the same group are ingested concurrently: the cheaper quote wins and
  `offerCount = 2`.

Stale replays: last quote wins by *processing* order, so a DLQ replay of an old
batch can overwrite a fresher quote. Phase 3 adds a version guard on the upsert
(`ON CONFLICT … WHERE excluded.fetched_at >= provider_offer.fetched_at`), using
`OfferBatch.fetchedAt` (ADR-0005 open issue 5).

### Cursor codec
`base64url(v1|sort|lastPrice|lastId|filterHash) + "." + base64url(HMAC-SHA256)`.
`filterHash` = first 16 hex chars of SHA-256 over the normalized filters (not the
page size, so clients may change page size between pages). Decoding rejects a bad
signature, an unknown version, a different sort or a different filter hash
(`InvalidCursorException` → HTTP 400). The HMAC secret is configuration.

### Search cache
Cache-aside, key `search:v1:<origin|*>:<destination|*>:<date|*>:<filterHash>:<pageSize>:<cursor|first>`.
After ingestion the affected routes' keys are evicted; keys with wildcards rely on
the TTL (30–120 s), which is the documented staleness bound. Departed offers are
excluded at query time (`departure > now`).

## Consequences
- Every use case is unit-testable with in-memory fakes; no container needed.
- The infrastructure can wire `RawOfferPublisher` to Kafka (ADR-0005) or, for a
  Kafka-less profile, directly to `IngestFlightsUseCase`.
- Open (phase 3, ADR-0005): expiry of withdrawn provider offers, rate-change re-pricing.
