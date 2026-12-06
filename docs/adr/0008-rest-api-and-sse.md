# ADR-0008: REST API, server-sent events and error model

- Status: Accepted (phase 4), revision 2 (quorum log #11 vetoed, #12 accepted)
- Overrides: spec §10 path variable `{itineraryId}`, which becomes `{offerId}`
- Refines: spec §10 (Search API), §11 (real-time updates), §4 (Interface layer)
- Related: ADR-0003 (money), ADR-0004 (cursor), ADR-0005 (outbox, DLQ replay), ADR-0007 (use cases)

## Context
Phase 3 delivered the use cases and adapters but no HTTP interface. The spec
requires:
- versioned REST endpoints;
- OpenAPI documentation;
- standardized errors;
- SSE for asynchronous updates.

The use cases are blocking (JDBC, `UnitOfWork`). Job transitions and read-model
changes are already raised as Spring application events
(`AggregationJobUpdatedEvent`, `OfferChangedEvent`). These events are published
synchronously, on the outbox relay thread, on a Kafka consumer thread or on an
aggregation worker thread.

Revision 2 answers the round-1 findings:
- SSE threading;
- caps on open streams;
- replay endpoint safety;
- job streams on instances that do not run the job;
- the wire formats;
- CORS.

## Decision

### Web stack
- **Server:** Spring MVC (`spring-boot-starter-webmvc`) with
  `spring.threads.virtual.enabled=true`. The use cases block, so a servlet stack
  avoids reactive wrappers around JDBC.
- **SSE:** `SseEmitter` uses async servlet processing and holds no thread while
  idle. The real limit is the connector's connections, so streams are capped (see
  [Server-sent events](#server-sent-events)).
- **Placement:** the web adapter is package `infrastructure.web`. Business
  endpoints call input ports only. The two operational endpoints, provider health
  and dead-letter replay, call infrastructure components directly. DTOs are
  records in `ApiModel`, and domain types never reach JSON.
- **OpenAPI 3:** springdoc `3.2.x`, built for Boot 4.2 and Jackson 3. Served at
  `/v3/api-docs` and `/swagger-ui.html`.
- **CORS:** `flights.web.allowed-origins` (empty by default, which disables CORS). The dashboard needs no CORS: the Vite dev server proxies `/api`, and in Docker Compose it is served behind the same origin. The `local` profile allows `http://localhost:5173` only for a dashboard that calls the API directly (`VITE_API_BASE`). It allows
  `GET`, `POST` and `OPTIONS` on `/api/**`, and exposes `Location` and `Retry-After`.

### Endpoints

| Method and path | Calls | Success | Errors |
|-----------------|-------|---------|--------|
| `GET /api/v1/flights/search` | `SearchFlightsUseCase` | 200 `SearchPage` | 400 |
| `GET /api/v1/flights/{offerId}` | `GetFlightOfferUseCase` | 200 `FlightOffer` | 400 (not a UUID), 404 (unknown or departed) |
| `POST /api/v1/aggregation/search` | `AggregateFlightsUseCase.start` | 202 `Job`, `Location: /api/v1/aggregation/{jobId}` | 400, 503 `capacity-exhausted` |
| `GET /api/v1/aggregation/{jobId}` | `AggregateFlightsUseCase.status` | 200 `Job` | 400, 404 |
| `GET /api/v1/aggregation/{jobId}/events` | status + job events | SSE `job` | 400, 404, 503 |
| `GET /api/v1/flights/changes` | offer change events | SSE `offer-change` | 400, 503 |
| `GET /api/v1/providers/health` | circuit breakers | 200 `ProviderHealth[]` | – |
| `GET /api/v1/airports` | `ListAirportsUseCase` | 200 `Airports` | – |
| `GET /api/v1/carriers` | `ListCarriersUseCase` | 200 `Carriers` | – |
| `POST /api/v1/admin/dead-letters/replay` | `DeadLetterReplayer` | 202 `Replay` | 400, 404, 503 |
| `GET /actuator/health` | Actuator | 200 / 503 (Actuator rules) | – |

Search parameters:

| Parameter | Format and rule |
|-----------|-----------------|
| `origin`, `destination` | IATA airport code listed by `GET /api/v1/airports` (`flights.airports`; an empty list accepts any code); otherwise 400 "is not a supported airport". The same rule applies to `POST /api/v1/aggregation/search` |
| `departureDate` | ISO date |
| `maxPrice` | Decimal; positive, at most 1,000,000,000 and at most the selling currency's decimals (2 for EUR) |
| `currency` | The selling currency; only allowed with `maxPrice`, otherwise 400 "only allowed with maxPrice" |
| `carrier` | IATA airline code listed by `GET /api/v1/carriers` (`flights.carriers`; an empty list accepts any code); otherwise 400 "is not a supported carrier" |
| `sort` | `PRICE_ASC` (default) or `PRICE_DESC` |
| `pageSize` | 1–100, default 20 |
| `cursor` | The opaque `nextCursor` of the previous page |

Supported airports and carriers come from configuration (`flights.airports`, `flights.carriers`) because the providers expose no coverage
endpoint and a reference-data table is not needed yet. The airport check applies to search and aggregation, the
carrier check to search; neither applies to the `/flights/changes` filters, which simply receive no events for an
unsupported value.

Unknown parameters are ignored. All validation errors are 400 `invalid-request`. A value of the wrong type is
described in client terms ("must be a number", "must be a whole number", "must be a date in YYYY-MM-DD format",
"must be a UUID"), never by a Java type name.

### Representations
Money is `{ "amount": "123.40", "currency": "EUR" }`. The amount is a plain
decimal string at the scale ADR-0003 produces, so clients never round or parse it
into a double. Times are ISO-8601 strings, and leg times keep the provider's
offset.

| Type | Fields |
|------|--------|
| `FlightOffer` | `id`, `origin`, `destination`, `departureDate`, `legs[]` (`carrier`, `flightNumber`, `origin`, `destination`, `departure`, `arrival`), `fare` (`cabin`, `checkedBags`, `refundable`), `provider`, `basePrice`, `markup`, `finalPrice`, `offerCount`, `cheapestOfGroup` (always `true`: the item won against `offerCount` quotes for the same itinerary and fare) |
| `SearchPage` | `items[]`, `nextCursor` (`null` on the last page), `hasNext`, `fromCache` |
| `Job` | `jobId`, `status` (`PENDING`, `RUNNING`, `COMPLETED`, `PARTIAL`, `FAILED`), `partial`, `origin`, `destination`, `departureDate`, `providers[]`, `offersReceived`, `failureReason`, `createdAt`, `completedAt` |
| `Job.providers[]` | `provider`, `status` (`SUCCEEDED`, `FAILED`, `TIMED_OUT`), `offers`, `malformedRecords`, `latencyMs`, `errorCode` (`null`, `TIMEOUT` or `PROVIDER_ERROR`) |
| `ProviderHealth` | `provider`, `circuitState` (`CLOSED`, `OPEN`, `HALF_OPEN`, …), `available` (false while `OPEN`), `failureRate`, `slowCallRate` (-1 until enough calls), `bufferedCalls`, `failedCalls`; the values are per instance |
| `Replay` request | `{ "partition": int ≥ 0, "offset": long ≥ 0 }` |
| `Replay` response | `{ partition, offset, eventId }`; `eventId` is `null` when the record has no `x-event-id` header |
| `Airports` | `airports[]`: supported IATA codes, sorted; empty when any code is accepted |
| `Carriers` | `carriers[]`: supported IATA airline codes, sorted; empty when any code is accepted |

Raw exception text never appears in a response:
- `providers[].errorCode` is coarse, and the provider's error message goes to the
  log only;
- `failureReason` is one of three fixed texts: "no provider answered",
  "aggregation capacity exhausted, retry later" or "internal error".

Flow for the dashboard:
1. `POST /aggregation/search`.
2. Follow the job (SSE or polling) until a final status. `partial` and
   `providers[]` drive the partial-results banner.
3. `GET /flights/search` reads the results.
4. Keep `/flights/changes` open for live price updates.

### Server-sent events
**Wire format:**
- `Content-Type: text/event-stream`.
- Each event has an `event:` name, an `id:` and JSON `data:`.
- Every event carries `retry: 3000`.
- A `:heartbeat` comment is sent every 15 s.
- `Cache-Control: no-cache` and `X-Accel-Buffering: no` stop proxies from
  buffering.
- `Last-Event-ID` is not honored. After a reconnect the client re-reads the job
  or re-runs the search.

| Event | `id` | `data` |
|-------|------|--------|
| `job` | `<jobId>:<status>` | `Job` |
| `offer-change` | `changeId` (de-duplicate on it: delivery is at least once) | `changeId`, `type` (`CREATED`, `UPDATED`, `REMOVED`), `offerId`, `origin`, `destination`, `departureDate`, `firstDepartureAt`, `previousPrice` (`null` on `CREATED`), `newPrice` (`null` on `REMOVED`) |

**Threading:**
- A listener never writes to a socket. It only offers the event to a bounded
  queue per stream (`flights.web.stream-buffer`, default 100), and it never
  throws.
- Each stream has its own virtual thread that drains the queue.
- A stream is closed when its queue is full, when a write fails or when its client
  disconnects. The outbox relay, the Kafka consumers and the aggregation workers
  are therefore never blocked by a client.

**Limits:**
- At most `flights.web.max-streams` open streams per instance (default 1000).
  Beyond that a request gets 503 `unavailable` with `Retry-After`.
- Streams time out after `flights.web.sse-timeout` (default 30 min), and the
  client reconnects.
- The open-stream count is a Micrometer gauge.

**Job stream:**
1. The request is validated and the job looked up before the stream opens, so a
   400 or 404 is still problem+json.
2. The stream registers for events first, then sends the snapshot read from
   `status(jobId)`.
3. Only forward transitions are sent (`PENDING` < `RUNNING` < final), and the
   stream completes after the final state. A job that is already final yields
   one event, and the stream completes.
4. Job events exist only on the instance running the job. Every open job stream
   therefore also re-reads its job every `flights.web.job-poll-interval`
   (default 2 s). A stream on any instance reaches the final state.

**Offer-change stream:**
- An `OfferChangeBroadcaster` fans each `OfferChangedEvent` out to the streams
  whose optional `origin` / `destination` / `departureDate` filter matches.
- In Kafka mode, every instance reads `flight.aggregated` with an assigned
  consumer: all partitions, starting at the end, no group management, never
  committing. It raises each record as an `OfferChangedEvent`, so offer-change
  streams work on any instance. The container needs a `group.id`, so it gets a
  throwaway one. It never joins the group or commits, so the broker keeps no state
  for it.
- In in-process mode, only the instance that holds the outbox-relay lock raises
  the event, so streams on other instances receive nothing. That mode is meant
  for one instance.

### Dead-letter replay
- The endpoint exists only when `flights.web.admin-enabled=true` (default
  `false`) and the pipeline mode is `kafka`. Otherwise it returns 404.
- The input is validated before any Kafka call. A partition outside the DLQ's
  partitions, or a negative offset, gives 400. The valid range assumes the DLQ has as many
  partitions as `flight.raw` (`flights.pipeline.partitions`, ADR-0005).
- No record at the position gives 404. A send or broker failure gives 503
  `unavailable`.
- There is no authentication yet, which is why the endpoint is off by default.

### Error model
Every error is RFC 9457 `application/problem+json`, with `type` = `/problems/<code>`,
`title`, `status` and `detail`. Validation happens before a stream opens, so an
error is never sent inside an open stream.

| Cause | Status | `type` |
|-------|--------|--------|
| `InvalidRequestException`, invalid code or id, unparsable parameter, missing or malformed body | 400 | `/problems/invalid-request`, plus `errors` (field → message) |
| `InvalidCursorException` | 400 | `/problems/invalid-cursor`; `detail` tells the client to restart without a cursor |
| Unknown offer, job or dead letter; disabled endpoint | 404 | `/problems/not-found` |
| Job rejected for lack of capacity | 503 + `Retry-After` | `/problems/capacity-exhausted`, plus `jobId` |
| Stream cap reached, broker failure on replay | 503 + `Retry-After` | `/problems/unavailable` |
| Spring MVC errors (405, 406, 415, 413) | Their own status | Spring's problem detail |
| Anything else | 500 | `/problems/internal-error`, with a fixed `detail` |

## Alternatives
- **WebFlux:** non-blocking SSE, but every use case would need wrapping on a
  bounded scheduler. With async servlets the idle streams are cheap enough.
- **WebSockets:** bidirectional, but the dashboard only receives updates. SSE
  reconnects automatically and works through plain HTTP proxies.
- **A random consumer group per instance on `flight.aggregated`:** simpler, but
  it leaves orphaned groups behind after every restart.
- **202 for a capacity rejection:** the job is already `FAILED`, so 202 would
  mislead clients and gateways. 503 with `Retry-After` invites a retry.

## Consequences
- The whole engine is reachable over HTTP, and the dashboard needs no other
  protocol.
- A slow or malicious SSE client can cost at most one stream slot and one buffer.
  It never stalls the pipeline.
- Job streams poll the database every 2 s per open stream. That is acceptable
  under the stream cap.
- Clients must de-duplicate offer changes by `id` and re-query after a reconnect.
- The replay endpoint stays disabled until a security layer exists.
- The operational endpoints bypass input ports by design. ArchUnit forbids
  business controllers from depending on output ports and adapters.
