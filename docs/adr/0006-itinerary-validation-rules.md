# ADR-0006: Itinerary validation rules ("dead legs" and invalid connections)

- Status: Accepted (phase 1)
- Refines: spec §3.5

## Context
"Dead legs" is not defined in the brief. Invalid provider data must be filtered,
not crash the pipeline, and the rejection reasons must be countable (metrics).

## Decision
Structural invariants that make an object meaningless are enforced by value-object
constructors (e.g. an `AirportCode` that is not 3 letters cannot exist, an
`Itinerary` with zero legs cannot exist). Adapters catch those and count the
record as malformed.

Business validity is checked by `ItineraryValidator`, which returns **all**
violations (not just the first) as a `ValidationResult`:

| Code | Level | Rule | Default |
|------|-------|------|---------|
| `SAME_ORIGIN_DESTINATION` | leg | leg origin = destination | – |
| `NON_POSITIVE_DURATION` | leg | arrival ≤ departure | – |
| `IMPLAUSIBLE_DURATION` | leg | duration > max leg duration | 20 h |
| `BROKEN_CONNECTION` | itinerary | leg *n* destination ≠ leg *n+1* origin | – |
| `CONNECTION_TOO_SHORT` | itinerary | layover < minimum connection time | 45 min |
| `LAYOVER_TOO_LONG` | itinerary | layover > maximum layover | 24 h |
| `CIRCULAR_ROUTE` | itinerary | an airport is visited twice (incl. return to origin) | – |
| `TOO_MANY_LEGS` | itinerary | legs > max | 4 |
| `DEPARTED` | offer | first departure ≤ now (`Clock`) | – |
| `INVALID_PRICE` | offer | base price is zero | – |
| `UNSUPPORTED_CURRENCY` | offer | no exchange rate to selling currency | – |

A leg failing any leg-level rule is a **dead leg**; an itinerary containing a
dead leg is rejected as a whole.

All thresholds live in `ValidationPolicy` (record with defaults), supplied by
configuration in the infrastructure layer.
