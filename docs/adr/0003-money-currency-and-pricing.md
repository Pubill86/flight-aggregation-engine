# ADR-0003: Money, currency conversion, markup and rounding

- Status: Accepted (phase 1)
- Refines: spec §3.4, §3.5 ("unsupported currencies")

## Context
Providers may quote in different currencies. "Cheapest", "max price" filters and
price-ordered keyset pagination all need one comparable currency. The spec asks
for BigDecimal and "a consistent rounding policy" without defining it.

## Decision
1. `Money(BigDecimal amount, Currency currency)` value object. Arithmetic only
   between equal currencies; negative amounts rejected.
2. The OTA has one configurable **selling currency** (default `EUR`).
3. `ExchangeRates` is a domain port (`Optional<BigDecimal> rate(from, to)`).
   An offer whose currency has no rate to the selling currency is **rejected**
   with violation `UNSUPPORTED_CURRENCY`. Same-currency rate is always 1.
4. Pricing pipeline, rounding exactly once at the end:
   ```
   base_sell  = base × rate             (full precision)
   final      = base_sell × (1 + markup) (full precision)
   final      = round(final, currency minor units, HALF_UP)
   base_sell  = round(base_sell, minor units, HALF_UP)   (for display)
   markup_amt = final − base_sell
   ```
   so `base + markup = final` always holds to the cent.
5. Default markup rate `0.05`, configurable, must be in `[0, 1)`.
6. `PricingService.price` accepts only a `ProviderOffer` (a base price), never a
   `FlightOffer`, so there is no code path that marks up an already marked-up
   price. `FlightOffer`'s constructor enforces `base + markup == final` and that its
   id derives from the selected offer's group (so persistence can rehydrate it but
   cannot build an inconsistent one). Re-pricing always starts again from the
   provider's base price, which makes it idempotent under Kafka redelivery.
7. **Rate snapshot per run:** an `ExchangeRates` instance is an immutable snapshot
   for the whole of one `aggregate()` call; refreshing means building a new
   snapshot for the next run. Otherwise an offer could pass validation and then
   fail conversion, or be selected at one rate and priced at another.
8. A `maxPrice` search filter must be in the selling currency; the application
   layer rejects other currencies as a client error (HTTP 400).
9. A base price of zero is rejected (`INVALID_PRICE`): no real fare is free, and
   a zero almost always means a parse error in the provider feed.

## Alternatives
- `HALF_EVEN` (banker's rounding): statistically unbiased, but customer-facing
  prices conventionally use `HALF_UP`. Rejected.
- Keep provider currency and compare at query time: breaks indexed price
  filtering and keyset ordering. Rejected.
