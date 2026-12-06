# System limitations and trade-offs

The current limits of the system and the costs of the main decisions. Rationale
for each decision: [architecture-decisions-and-ai-tools.md](architecture-decisions-and-ai-tools.md). Contracts,
store choices, resilience values and their trade-offs in one place:
[architecture-trade-offs.md](../docs/architecture/architecture-trade-offs.md).

## Delivery status

| Scope | Status |
|-------|--------|
| Domain, application, infrastructure adapters, Kafka pipeline, mock providers (Phases 1–3) | Done; 499 tests at the Phase 3 gate (quorum #10), D3 quorum approved |
| REST API with OpenAPI, SSE, DLQ replay endpoint (Phase 4) | Done; ADR-0008 accepted (#12); 544 backend tests; D3 Phase 4 gate approved (#13) |
| React dashboard (Phase 4) | Done; 48 Vitest tests; checked against the running engine; D3 Phase 4 gate approved (#13) |
| `docker compose up --build`, observability, k6 load tests (Phase 5) | Done; ADR-0009 accepted; D3 Phase 5 gate approved (#15). Since then: supported airport and carrier lists, REST error-contract and audit fixes, 594 backend and 66 dashboard tests |
| Kubernetes manifests (Phase 6) | Not started; optional |

## Limitations

### Search and pagination
- **No jump to page *p*.** Keyset pagination only moves forward from a cursor.
- **Pages are not taken from one snapshot.** An offer whose price changes between
  page requests can be skipped or seen twice.
- **Searches without a full route** (origin, destination and date) cannot use the
  route prefix of the search index. Their cost depends on how selective the
  filters are, and their cached pages are dropped on every ingested change.
- **Exact departure date only.** There is no date-range or flexible-date search.
- **The airport list is configuration.** `flights.airports` holds the 16 airports the mock providers serve plus
  the 9 extra airports of the performance seed. No provider serves those 9, so an aggregation for them completes
  with no offers. A provider that adds a destination needs a configuration change first. Removing an airport makes
  its stored offers unsearchable (400, not an empty page). An empty list accepts any IATA code. The same holds for
  `flights.carriers`, the carriers accepted as the search filter: the 10 the mock providers serve plus AZ from the
  performance seed.
- **1M rows measured on one laptop.** The k6 results ([perf/README.md](../perf/README.md))
  come from one engine instance with k6 on the same machine and a warm database.
  Right after a PostgreSQL restart, cold-search p95 rose to 3.8 s until the
  buffers filled. One instance serves about 280 searches/s before its 2 vCPU
  limit; more needs more instances.
- **Seeded offers have no provider quotes.** They carry the current rates version,
  so maintenance keeps them; raising `flights.rates-version` removes them, since
  they cannot be repriced.

### Data freshness and pricing
- **A price can be up to 6 h old.** A quote not confirmed within
  `flights.quote-max-age` (6 h) expires. Until then, the last answer stands.
- **Exchange rates come from configuration.** They are not live: changing them
  means raising `flights.rates-version`, which triggers repricing in maintenance.
- **One selling currency.** All prices are shown and filtered in EUR.
- **Arrival time is not part of the fingerprint.** Two offers that differ only in
  arrival time are merged.

### Pipeline and operations
- **An empty answer withdraws quotes.** A broken provider that answers HTTP 200
  with an empty list withdraws its quotes for that route (open risk, ADR-0005).
- **A persistent transient error stalls its partition.** Such errors retry
  without limit, so the partition waits. Consumer lag is exported and charted in
  Grafana, but no alert rules are defined.
- **Publishing is not atomic with the job record.** A failed publish marks that
  provider `FAILED`; the job does not roll back.
- **Async jobs only.** Clients follow a job over SSE or by polling, then search.
- **Single PostgreSQL instance, 6 partitions per topic.** Batches are keyed by
  route, so a hot route stays on one partition.
- **Redis must run with `noeviction`, and Redis Cluster is not supported yet.**
  The Lua scripts build keys from arguments (items N1 and N2 in quorum log #10).
- **Size limits near 16 MiB.** A dead letter close to 16 MiB may not fit back with
  its failure headers (N3). `max.message.bytes` is applied only when a topic is
  created (N4).
- **The provider contracts are assumptions.** No real mock services were supplied,
  so the [documented contracts](../docs/providers/README.md) are our own.

### Backpressure
No dedicated backpressure mechanism is added: it comes from how work enters and
leaves the system.
- **Pull-based consumption with manual acks.** Each `flight.raw` record is
  processed on the listener thread (3 consumers, at most 50 records per poll) and
  acknowledged only after its transaction commits. When PostgreSQL slows down, the
  consumers poll less and the backlog waits as lag on Kafka's disk, not in memory.
  There is no hand-off queue to fill, so no partition pausing is needed.
- **Waits never cost the partitions.** A duplicate still in progress is answered
  with `nack(1 s)`, which pauses the partition while polling continues. Error
  back-offs (1 s doubling to 30 s) stay well below `max.poll.interval.ms` (5 min),
  so a slow downstream never triggers a rebalance.
- **Bounded admission at every entry point.**
  - Aggregation jobs: 8 threads and a queue of 100; beyond that `POST
    /aggregation/search` answers 503 `capacity-exhausted` with `Retry-After: 5`.
    Jobs are the only producer of `flight.raw`, so this also bounds the producer
    rate, without broker quotas.
  - Provider calls: a bulkhead of 100 concurrent calls per provider with no
    waiting, behind the circuit breaker.
  - SSE: at most 1,000 streams per instance (503 beyond), and a bounded buffer of
    100 events per stream; a client that falls behind is disconnected.
- **Not added, by design:** partition pausing around an internal queue, broker
  quotas, lag-driven 429s and single-flight search. The first three duplicate what
  the points above already bound. Single-flight would reduce the burst of identical
  searches on a popular route right after an eviction; cold searches already meet
  the k6 targets at 1M rows, so it is left out.
- **Limit: the outbox relay holds its transaction during the Kafka send** (up to
  the 10 s send timeout). If Kafka slows down, the relay holds a PostgreSQL
  connection meanwhile.

### HTTP API and live updates
- **No authentication.** The API is open. The dead-letter replay endpoint is
  therefore off by default (`flights.web.admin-enabled`).
- **At most 1,000 open SSE streams per instance** (`flights.web.max-streams`);
  further requests get 503. A client that falls 100 events behind is
  disconnected.
- **No resume after a reconnect.** `Last-Event-ID` is not honored: clients
  re-read the job or re-run the search. Offer changes are delivered at least once,
  so clients de-duplicate by event id.
- **Job streams poll.** Each open job stream re-reads its job every 2 s, so a job
  can be followed from any instance.
- **In-process mode is single-instance for live changes.** Only the instance that
  relays the outbox raises offer changes. Kafka mode serves them on every
  instance.

### Deployment and observability
- **A local stack, not a production topology.** One Kafka broker without
  replication, one PostgreSQL and one Redis. PostgreSQL, Redis and Kafka are not
  published to the host; inspect them with `docker compose exec`. The other ports are bound to `127.0.0.1`.
- **Consumer group renamed.** Ingestion now consumes as `flights-ingestion` instead of `raw-offers`. An existing
  deployment re-reads `flight.raw` (up to 7 days) once on upgrade; idempotency and stale-batch checks absorb it.
- **Default secrets in Compose.** The cursor secret and database password have
  local defaults; set `CURSOR_SECRET` and `DB_PASSWORD` for anything shared.
- **The images do not run the Java tests.** `mvn verify` must run before the
  images are built. The dashboard image does run its tests.
- **Correlation ids change at the job.** HTTP and job logs carry the request's
  id; consumer logs carry the job id. The `202` answer carries both; job log lines
  name the job id only at warning level and above.
- **Prometheus 3 needs the classic text format** (`scrape_protocols` in
  `ops/prometheus/prometheus.yml`): the endpoint answers 406 to newer formats.
- **No Kubernetes manifests yet** (Phase 6, optional).

### Dashboard
- **One browser smoke test.** `perf/k6/browser-smoke.js` runs the COMPLETED and
  PARTIAL flows against the composed stack. Everything else is tested with Vitest
  against a faked `fetch` and `EventSource`.
- **No URL state.** Filters and loaded pages are not kept in the address, so a
  reload starts over.
- **Live changes are applied in place.** A changed price is updated where the
  offer is, without re-sorting. Created or repriced offers that are not loaded are announced
  only when their price falls inside the loaded range and under the max price, and
  the "Lowest price" marker is hidden until a refresh shows them. While the list is
  empty (a job ends before ingestion writes its offers), created offers reload it
  once, 300 ms after the first one, instead of being announced.
- **Live changes know the route, not the other filters.** An offer-change event
  carries no carrier, so a created offer of another carrier can be announced, and
  an updated price can rise above the max price until the next refresh.
- **A reconnect reloads the first page.** Missed changes are not replayed, so the
  list re-queries and pages loaded with "load more" are dropped.
- **A refused stream is reopened after a delay.** After a non-200 answer (503 at
  the stream cap, or a gateway error) the dashboard reopens the change stream
  after 3, 6, 12, then 30 s; it does not read `Retry-After`.
- **Not covered by tests:** keyboard and screen-reader behavior beyond labels and
  roles, races between "load more" and a new search, and browser `EventSource`
  reconnection (the fake only simulates it).

## Trade-offs

| Decision | Benefit | Cost |
|----------|---------|------|
| Keyset pagination | Constant page cost at any depth; stable under concurrent writes | No random page access; pages are not from one snapshot |
| Denormalized `flight_offer` with a `jsonb` aggregate | One indexed read per page, no joins | Search columns must be kept in sync with the payload on every write |
| Cheapest offer recomputed from PostgreSQL in one transaction | One place decides the read model; withdrawals and expiries are consistent | Every batch locks its groups and re-reads their quotes |
| Two Kafka topics instead of five | Fewer hops, serializations and failure modes | No intermediate topics to replay or inspect between steps |
| Redis guard in front of `processed_event` | Duplicates are rejected without a database round trip | Two layers to reason about; the guard is optional, so correctness rests on PostgreSQL alone |
| Transactional outbox | Change events never contradict committed data | Events lag the commit by one relay cycle; a relay failover may re-send a few events |
| Unlimited retries for transient errors | A database outage does not flood the DLQ | Partitions stall while the outage lasts |
| Generation-counter cache eviction | Eviction cost is independent of the keyspace | A wildcard page is dropped on every change; Redis must not evict the counters |
| Snapshot replacement per provider and route | Withdrawn quotes disappear and cannot come back on a replay | An erroneous empty answer withdraws valid quotes |
| One rounding step with `HALF_UP` | Base + markup = final, to the cent | Small statistical bias compared with `HALF_EVEN` |
| Mock providers built in-house | Latency, errors and malformed data can be injected on demand | The contracts may differ from real providers |
| Maven modules + ArchUnit for isolation | The domain cannot depend on a framework | More modules and wiring than a single-module layout |
| Spring MVC on virtual threads instead of WebFlux | Blocking use cases stay simple; idle SSE streams hold no thread | Connections, not threads, limit the number of streams |
| Money as decimal strings in JSON | Clients never round or lose cents | Clients parse a string to do arithmetic |
| A bounded queue and a thread per SSE stream | A slow client never stalls the outbox relay or a consumer | Memory per stream; slow clients are cut off |
| Dashboard state in React hooks, no state library or generated client | Few dependencies; API calls stay in `src/api` | Types in `src/api/types.ts` are kept in step with ADR-0008 by hand |
| nginx serves the dashboard and proxies `/api` | One origin: no CORS, and SSE works through the proxy | One more hop; buffering must stay off for event streams |
| Metrics recorded by infrastructure decorators and listeners | The application layer stays free of Micrometer | Job and provider metrics are recorded per instance, from final job states only |
| Agent quorum before each phase gate | Independent review; 4 vetoes caught real defects | Slower iterations; every change needs evidence and votes |
