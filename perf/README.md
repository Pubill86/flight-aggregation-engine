# Performance and smoke tests

k6 scenarios, a read-model seed and a Kafka replay script, run against the composed stack
(`docker compose up --build`). They cover the performance scenarios of the specification (§12) and the
scripted browser smoke test of the Phase 5 entry criteria.

| Scenario (spec §12) | Tool |
|---|---|
| 100,000 and 1,000,000 flight combinations | `seed/seed-offers.sql`, then `k6/search.js` |
| Concurrent search requests | `k6/search.js`, scenario `cold_search` |
| Redis cache hits | `k6/search.js`, scenario `cached_search` |
| Deep keyset pagination | `k6/search.js`, scenario `deep_pagination` |
| Provider failures | `k6/aggregation.js` |
| Duplicate event replay, Kafka consumer lag | `kafka-replay.sh` |
| Dashboard flows COMPLETED and PARTIAL | `k6/browser-smoke.js` |

## Assumptions

- **Volume.** 1,000,000 combinations a day is about 12 offers/s on average. The pipeline is sized for bursts, so
  the targets below are for sustained load well above that average.
- **Read model at 1M rows.** One offer per combination: 1M `flight_offer` rows, about 1 GB with indexes. 5 % of
  the rows are on one route and date (MAD-JFK, 2027-01-15) to exercise deep pagination; the rest spread over 380
  routes and 60 dates, about 44 offers per route and date.
- **One engine instance** with the Compose limits: 2 vCPU and 1 GB for the engine, 1 vCPU and 1.5 GB for
  PostgreSQL (`shared_buffers` 384 MB). More throughput means more instances (stateless HTTP, consumer group).
- **Search mix.** 40 searches/s on random routes and filters (cache misses) plus 120 searches/s on three popular
  routes (cache hits): 160 searches/s per instance.
- **Warm database.** The targets assume the hot part of the read model is in memory, as in steady state. Right
  after a PostgreSQL restart, tail latency is several times higher until the buffers are warm.
- **Provider behavior.** Each mock answers HTTP 500 to 30 % of the attempts and takes 100–2000 ms. A provider
  call is retried once (`max-attempts: 2`).

## Targets

| Metric | Target |
|---|---|
| Errors (`http_req_failed`) | < 1 % |
| Cold search p95 | < 300 ms |
| Cached search p95 | < 50 ms |
| Deep page p95, including the last pages of a 50,000-offer route | < 300 ms |
| Aggregation job p95, from request to final status, with failing providers | < 13 s (12 s fan-out deadline) |
| Jobs FAILED with 30 % provider errors | < 5 % |
| Jobs not final after 15 s, or refused for capacity, at 2 jobs/s | 0 |
| Duplicate replay | No change to offers, prices, processed events or change events |

## Results (2026-12-05)

Measured on a Windows 11 laptop with Docker Desktop. k6 runs on the same machine, inside the Compose network.

| Run | Result |
|---|---|
| Search, 100k rows, 160 searches/s for 30 s | p95: cold 21 ms, cached 14 ms, deep pages 56 ms. 0 errors. |
| Search, 1M rows, 160 searches/s for 60 s, warm | p95: cold 53 ms, cached 7 ms, deep pages 30 ms, last 10 of 500 pages 16 ms. 10,594 requests, 0 errors. |
| Search, 1M rows, right after a PostgreSQL restart | Targets missed: cold p95 3.8 s while the buffers fill. |
| Search saturation, 100k rows, 400 searches/s offered | About 280 searches/s served; the engine is CPU-bound at its 2-vCPU limit. |
| Aggregation, 2 jobs/s for 60 s, 30 % provider errors | 120 jobs: 0 FAILED, 32 % PARTIAL, p95 4.05 s, 0 stuck, 0 refused. About 108 offers/s ingested (about 9M a day). |
| Duplicate replay of 668 `flight.raw` records | No business record changed; the consumer kept up (lag stayed at 0 at 1 s sampling). |
| Browser smoke test | 13/13 checks: COMPLETED with offers and the cheapest marker; PARTIAL with the banner naming Gamma. |

## Running

All commands run from the repository root with the stack up. The k6 containers join the Compose network
(`flight-aggregation_default`, from the project name in `docker-compose.yml`; adjust it if you start the stack with
`-p`), so they address services by name.

```bash
# Seed the read model (re-running replaces the seeded rows; they carry the current rates version,
# so maintenance keeps them until the rates version is raised)
docker compose exec -T postgres psql -U flights -d flights -v rows=1000000 < perf/seed/seed-offers.sql

# Search load: concurrent searches, cache hits, deep pagination
docker run --rm --network flight-aggregation_default -v "$PWD/perf/k6:/scripts" \
  -e BASE_URL=http://backend:8080 -e DEEP_PAGES=500 grafana/k6 run /scripts/search.js

# Aggregation with failing providers (restores the mock defaults at the end)
docker run --rm --network flight-aggregation_default -v "$PWD/perf/k6:/scripts" \
  -e BASE_URL=http://backend:8080 -e MOCK_URLS=http://mock-alpha:8090,http://mock-beta:8090,http://mock-gamma:8090 \
  grafana/k6 run /scripts/aggregation.js

# Duplicate replay and consumer lag (after some aggregation jobs)
perf/kafka-replay.sh

# Browser smoke test of the dashboard
docker run --rm --network flight-aggregation_default -v "$PWD/perf/k6:/scripts" \
  -e DASHBOARD_URL=http://frontend -e MOCK_ALPHA_URL=http://mock-alpha:8090 \
  -e MOCK_BETA_URL=http://mock-beta:8090 -e MOCK_GAMMA_URL=http://mock-gamma:8090 \
  grafana/k6:latest-with-browser run /scripts/browser-smoke.js
```

In Git Bash on Windows, prefix the `docker run` commands with `MSYS_NO_PATHCONV=1` and use `$(pwd -W)` instead of
`$PWD`. Rates and durations are overridable: `COLD_RATE`, `CACHED_RATE`, `DURATION`, `JOB_RATE`, `ERROR_RATE`.

The Grafana dashboard (`docker compose --profile observability up`) shows the same signals during a run: search
and provider latency, cache hit ratio, circuit states, consumer lag and dead letters.
