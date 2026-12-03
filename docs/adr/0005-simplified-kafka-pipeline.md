# ADR-0005: Simplified Kafka pipeline (two processing hops)

- Status: Proposed – to be ratified by D1 quorum at the start of phase 3
- Deviates from: spec §5 recommended topics

## Context
The spec proposes `flight.raw → flight.normalized → flight.validated →
flight.aggregated` (+ DLQ). Validation is a pure in-memory function of a
normalized offer; a separate hop only adds serialization, latency and a failure
mode. Aggregation (cheapest per group) needs *all* offers of a fingerprint, which
arrive at different times from different providers.

## Decision
```
providers ─► flight.raw (key: provider:batchId)
             └► NormalizeAndValidate consumer ─► flight.offers (key: fingerprint)
                                                 └► Aggregation consumer
                                                     ├ upsert provider_offer (ON CONFLICT)
                                                     ├ recompute best offer for the group from PostgreSQL
                                                     ├ upsert flight_offer if winner/price changed
                                                     └ outbox row ─► flight.aggregated (cache evict, SSE)
any stage after N retries ─► <topic>.dlq
```
- PostgreSQL holds the state of "all offers for a group", so the aggregator is
  stateless and idempotent: replaying an event re-runs an upsert and a
  recompute that yields the same result.
- Redis `SET NX` with TTL is only a fast-path duplicate filter.

## Open issues (must be resolved before ratification)
1. **Withdrawn / expired provider offers.** An offer a provider stops returning
   keeps its `provider_offer` row and could keep winning. Candidate rule:
   `last_seen_at` + per-provider batch supersede (offers of a provider not present
   in its latest complete batch for a route/date are expired), plus a TTL.
2. **Departed offers.** `DEPARTED` is only checked at ingest. Search must exclude
   departed offers (`first_departure > now()` predicate) and a scheduled purge must
   delete them.
3. **Re-pricing on rate change.** A new rates snapshot must trigger re-pricing of
   affected groups from the stored provider base price (ADR-0003 §6).
4. **Departure date correctness.** Provider contracts (`docs/providers/`) must
   require local origin offsets, or adapters must resolve the airport time zone.

## Sizing
1M combinations/day ≈ 12 msg/s average. Designing for a burst of the whole day in
10 minutes (~1.7k msg/s): 6 partitions, 3 consumers, batch upserts of 500 rows
fit comfortably in one PostgreSQL instance.
