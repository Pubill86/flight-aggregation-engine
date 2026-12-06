# API examples (curl)

Every endpoint of the engine (`:8080`) and the provider mocks (`:8090`), with values that work against a local
stack. The same requests are in [`flight-aggregation.postman_collection.json`](flight-aggregation.postman_collection.json)
(import it in Postman; it captures `jobId`, `offerId` and `cursor` automatically).

Prerequisites: the engine and the mocks running, either with `docker compose up --build` or from source (see the
README). Expose the dead-letter replay with `ADMIN_ENABLED=true`. Run from source, all three mocks share
`http://localhost:8090`; in Docker Compose each has its own port: Alpha `8091`, Beta `8092`, Gamma `8093`, and fault
injection applies per container. The examples use bash; in PowerShell call
`curl.exe` and replace the `\` line continuations.

```bash
B=http://localhost:8080
M=http://localhost:8090
```

Rules that the examples rely on:

- `departureDate` must not be in the past; `2027-01-15` is used throughout.
- Search returns offers only for routes that a completed aggregation job has loaded.
- A cursor is bound to the filters it was issued for: send the same filters with it.
- Every error is `application/problem+json` (RFC 9457).

## 1. Aggregation jobs

Start a job. The answer is `202` with a `Location` header; `503 capacity-exhausted` with `Retry-After` when 8 jobs run
and 100 are queued.

```bash
curl -i -X POST "$B/api/v1/aggregation/search" \
  -H 'Content-Type: application/json' \
  -d '{"origin":"MAD","destination":"JFK","departureDate":"2027-01-15"}'
```

Capture the job id, then read its status until it is `COMPLETED`, `PARTIAL` or `FAILED`:

```bash
JOB=$(curl -s -X POST "$B/api/v1/aggregation/search" -H 'Content-Type: application/json' \
  -d '{"origin":"MAD","destination":"BCN","departureDate":"2027-01-15"}' | sed 's/.*"jobId":"\([^"]*\)".*/\1/')
curl -s "$B/api/v1/aggregation/$JOB"
```

Follow the job as server-sent events (`event:job`, one per status change; the stream ends after the final status):

```bash
curl -N "$B/api/v1/aggregation/$JOB/events"
```

## 2. Flight search

First page of a route; send it twice to see `"fromCache":true` (60 s TTL):

```bash
curl -s "$B/api/v1/flights/search?origin=MAD&destination=JFK&departureDate=2027-01-15&pageSize=5"
```

Next page: repeat the filters and add the `nextCursor` of the previous page.

```bash
CURSOR=$(curl -s "$B/api/v1/flights/search?origin=MAD&destination=JFK&departureDate=2027-01-15&pageSize=5" \
  | sed 's/.*"nextCursor":"\([^"]*\)".*/\1/')
curl -s "$B/api/v1/flights/search?origin=MAD&destination=JFK&departureDate=2027-01-15&pageSize=5&cursor=$CURSOR"
```

All filters. `maxPrice` is in the selling currency (`EUR`), positive, at most `1000000000` and with at most 2
decimals; `carrier` is an IATA code, `sort` is `PRICE_ASC` (default)
or `PRICE_DESC`, `pageSize` is 1–100 (default 20):

```bash
curl -s "$B/api/v1/flights/search?origin=MAD&destination=JFK&departureDate=2027-01-15&maxPrice=900&currency=EUR&carrier=IB&sort=PRICE_DESC&pageSize=10"
```

No filters:

```bash
curl -s "$B/api/v1/flights/search?pageSize=5"
```

Offer by id (take an `id` from a search result):

```bash
OFFER=$(curl -s "$B/api/v1/flights/search?origin=MAD&destination=JFK&departureDate=2027-01-15&pageSize=1" \
  | sed 's/.*"items":\[{"id":"\([^"]*\)".*/\1/')
curl -s "$B/api/v1/flights/$OFFER"
```

## 3. Live offer changes (SSE)

Open the stream, then start an aggregation for a route with new or changed offers in another terminal (for example
`MAD`→`CDG` on `2027-02-01`). Events are named `offer-change`; an unchanged route produces none. All filters are
optional.

```bash
curl -N "$B/api/v1/flights/changes?origin=MAD&destination=CDG&departureDate=2027-02-01"
curl -N "$B/api/v1/flights/changes"
```

## 4. Operations

Provider health (circuit breaker per provider). An `OPEN` circuit is reported until the next call to that provider
moves it to `HALF_OPEN`.

```bash
curl -s "$B/api/v1/providers/health"
```

Supported airports: origin and destination must be one of these codes (`flights.airports`), otherwise 400.

```bash
curl -s "$B/api/v1/airports"
```

Supported carriers: the search `carrier` filter must be one of these codes (`flights.carriers`), otherwise 400.

```bash
curl -s "$B/api/v1/carriers"
```

Dead-letter replay. Produce a dead letter by publishing a record the engine cannot decode, find its position, then
replay it (a malformed record goes back to the DLQ; the response's `eventId` is `null` because the probe has no
`x-event-id` header):

```bash
echo 'probe|{"not":"a batch"}' | MSYS_NO_PATHCONV=1 docker exec -i <kafka container> /opt/kafka/bin/kafka-console-producer.sh \
  --bootstrap-server localhost:9092 --topic flight.raw --property parse.key=true --property key.separator='|'
MSYS_NO_PATHCONV=1 docker exec <kafka container> /opt/kafka/bin/kafka-get-offsets.sh \
  --bootstrap-server localhost:9092 --topic flight.raw.dlq          # partition:end-offset; the record is at end-offset - 1
curl -i -X POST "$B/api/v1/admin/dead-letters/replay" \
  -H 'Content-Type: application/json' -d '{"partition":4,"offset":0}'
```

`<kafka container>` is the Kafka container: `flight-aggregation-kafka-1` in Docker Compose. `MSYS_NO_PATHCONV=1` is
only needed in Git Bash on Windows.

## 5. Actuator and API docs

```bash
curl -s "$B/actuator/health"
curl -s "$B/actuator/info"
curl -s "$B/actuator/metrics"
curl -s "$B/actuator/metrics/flights.sse.streams"
curl -s "$B/actuator/metrics/jvm.memory.used?tag=area:heap"
curl -s "$B/v3/api-docs"
```

Swagger UI: open `http://localhost:8080/swagger-ui.html` in a browser.

## 6. Mock providers

```bash
curl -s "$M/alpha/flights?from=MAD&to=JFK&date=2027-01-15"                      # JSON
curl -s "$M/beta/availability?origin=MAD&destination=JFK&departureDate=2027-01-15"  # XML
curl -s "$M/gamma/search?o=MAD&d=JFK&dt=2027-01-15"                             # CSV
curl -s "$M/admin/faults"
```

Fault injection (`errorRate` per attempt, latency in milliseconds):

| Body | Effect on the next jobs |
|---|---|
| `{"errorRate":0.0,"latencyMinMs":100,"latencyMaxMs":300}` | Every job `COMPLETED`. |
| `{"errorRate":0.5,"latencyMinMs":100,"latencyMaxMs":300}` | Often `PARTIAL` (one retry per provider). |
| `{"errorRate":1.0,"latencyMinMs":0,"latencyMaxMs":10}` | Every job `FAILED`; circuits open when at least 50% of the last 20 calls failed (10 minimum), for 30 s. |
| `{"errorRate":0.0,"latencyMinMs":6000,"latencyMaxMs":6500}` | Both 5.5 s attempts time out: `PROVIDER_ERROR` after about 11.5 s. |
| `{"errorRate":0.10,"latencyMinMs":100,"latencyMaxMs":5000}` | Defaults. |

```bash
curl -s -X PUT "$M/admin/faults" -H 'Content-Type: application/json' \
  -d '{"errorRate":1.0,"latencyMinMs":0,"latencyMaxMs":10}'
```

## 7. Error examples

| Request | Status |
|---|---|
| `POST /api/v1/aggregation/search` with `"destination":"MAD"` and `"origin":"MAD"` | 400 |
| `POST /api/v1/aggregation/search` with `"departureDate":"2020-01-01"` | 400 |
| `GET /api/v1/flights/search?pageSize=101` | 400 |
| `GET /api/v1/flights/search?origin=XYZ` or `POST /api/v1/aggregation/search` with `"origin":"XYZ"` | 400, `"origin": "is not a supported airport"` |
| `GET /api/v1/flights/search?carrier=ZZ` | 400, `"carrier": "is not a supported carrier"` |
| `GET /api/v1/flights/search?maxPrice=300.125` or `maxPrice=1E%2B20` | 400 |
| `GET /api/v1/flights/search?maxPrice=500&currency=USD` | 400 |
| `GET /api/v1/flights/search?currency=EUR` (no `maxPrice`) | 400, `"currency": "only allowed with maxPrice"` |
| `GET /api/v1/flights/search?departureDate=15/01/2027` | 400, `"departureDate": "must be a date in YYYY-MM-DD format"` |
| `GET /api/v1/flights/search?cursor=junk` | 400 `invalid-cursor` |
| `GET /api/v1/aggregation/not-a-uuid` | 400 |
| `GET /api/v1/aggregation/00000000-0000-0000-0000-000000000000` | 404 |
| `GET /api/v1/flights/00000000-0000-0000-0000-000000000000` | 404 |
| `POST /api/v1/admin/dead-letters/replay` with `{"partition":0,"offset":0}` and no record there | 404 |

```bash
curl -s -X POST "$B/api/v1/aggregation/search" -H 'Content-Type: application/json' \
  -d '{"origin":"MAD","destination":"MAD","departureDate":"2027-01-15"}'
curl -s "$B/api/v1/flights/search?cursor=junk"
```
