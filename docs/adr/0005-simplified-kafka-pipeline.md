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

## Amendment after phase 2 (ADR-0007) – to be ratified with this ADR
The provider adapters already map their wire format to domain `ProviderOffer`s
(`FlightProviderPort`), so `flight.raw` carries normalized `OfferBatch`es and the
separate normalization hop disappears. Validation, de-duplication, selection and
pricing run in `IngestFlightsUseCase` on the consumer of `flight.raw`, which writes
`provider_offer`/`flight_offer` and the outbox in one transaction:
```
providers ─► adapters (normalize) ─► flight.raw (key: provider:batchId, OfferBatch)
             └► Ingestion consumer (IngestFlightsUseCase: validate, dedup, select, price)
                 ├ lock affected groups, upsert provider_offer, recompute flight_offer
                 └ outbox row ─► flight.aggregated (cache evict, SSE)
```
`flight.offers` keyed by fingerprint is therefore not needed: concurrent consumers
are serialized per group by `ProviderOfferRepository.lockGroups` (ADR-0007). A
consumer that receives `IN_PROGRESS` must not block its partition: it pauses and
seeks back with backoff.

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
5. **Stale replays.** A replayed (DLQ) or delayed batch must not overwrite a newer
   quote: version guard on `provider_offer.fetched_at` (ADR-0007).
6. **Stuck jobs.** A job whose final state could not be saved stays `RUNNING`; a
   scheduled sweeper fails jobs older than the fan-out deadline plus a margin.

## Sizing
1M combinations/day ≈ 12 msg/s average. Designing for a burst of the whole day in
10 minutes (~1.7k msg/s): 6 partitions, 3 consumers, batch upserts of 500 rows
fit comfortably in one PostgreSQL instance.
