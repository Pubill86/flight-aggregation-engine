import { compareDecimal, duration, localTime, money, stops } from '../format';
import type { DisplayedOffer } from '../hooks/useFlightSearch';
import type { ApiError } from '../api/client';
import type { Sort } from '../api/types';

interface Props {
  items: DisplayedOffer[];
  sort: Sort;
  loading: boolean;
  error: ApiError | null;
  hasNext: boolean;
  fromCache: boolean;
  newOffers: number;
  searched: boolean;
  onLoadMore: () => void;
  onRefresh: () => void;
}

/**
 * The offer with the lowest final price of the whole result, or null when the loaded offers cannot show it: when
 * sorted highest first with pages still to load, or when prices are in more than one currency. Sorted lowest first,
 * the first page holds the lowest price; the caller hides the marker once an unloaded offer may have become cheaper.
 */
export function lowestPriceId(items: DisplayedOffer[], sort: Sort, hasNext: boolean): string | null {
  const available = items.filter((item) => !item.removed);
  if (sort === 'PRICE_DESC' && hasNext) return null;
  if (new Set(available.map((item) => item.finalPrice.currency)).size > 1) return null;
  let best: DisplayedOffer | null = null;
  for (const item of available) {
    if (!best || compareDecimal(item.finalPrice.amount, best.finalPrice.amount) < 0) best = item;
  }
  return best?.id ?? null;
}

function OfferCard({ offer, lowest }: { offer: DisplayedOffer; lowest: boolean }) {
  const first = offer.legs[0];
  const last = offer.legs[offer.legs.length - 1];
  const change = offer.previousPrice ? compareDecimal(offer.finalPrice.amount, offer.previousPrice.amount) : 0;

  return (
    <li className={`offer${offer.removed ? ' removed' : ''}${lowest ? ' lowest' : ''}`} data-testid={`offer-${offer.id}`}
      aria-label={`${offer.origin} to ${offer.destination}, ${first ? localTime(first.departure) : ""}, ${money(offer.finalPrice)}${offer.removed ? ", no longer available" : ""}`}
    >
      <div className="itinerary">
        <div className="times">
          <span className="time">{first && localTime(first.departure)}</span>
          <span className="route">
            {offer.origin} → {offer.destination}
          </span>
          <span className="time">{last && localTime(last.arrival)}</span>
        </div>
        <div className="meta">
          {duration(offer.legs)} · {stops(offer.legs)} ·{' '}
          {offer.legs.map((l) => `${l.carrier}${l.flightNumber}`).join(' + ')}
        </div>
        <div className="meta">
          {offer.fare.cabin} · {offer.fare.checkedBags} checked bag{offer.fare.checkedBags === 1 ? '' : 's'} ·{' '}
          {offer.fare.refundable ? 'Refundable' : 'Non-refundable'} · via {offer.provider}
        </div>
      </div>
      <div className="price">
        <div className="badges">
          {lowest && <span className="badge best">Lowest price</span>}
          {offer.cheapestOfGroup && (
            <span className="badge" title="Cheapest of the quotes received for this itinerary and fare">
              Cheapest of {offer.offerCount} quote{offer.offerCount === 1 ? '' : 's'}
            </span>
          )}
        </div>
        <div className="final" aria-label="Final price">
          {money(offer.finalPrice)}
        </div>
        {offer.previousPrice && change !== 0 && (
          <div className={`price-change ${change < 0 ? 'down' : 'up'}`} role="status">
            {change < 0 ? '▼' : '▲'} was {money(offer.previousPrice)}
          </div>
        )}
        {offer.removed ? (
          <div className="unavailable">No longer available</div>
        ) : (
          !offer.previousPrice && (
            <div className="breakdown">
              {money(offer.basePrice)} + {money(offer.markup)} fee
            </div>
          )
        )}
      </div>
    </li>
  );
}

export function ResultsList(props: Props) {
  const { items, sort, loading, error, hasNext, fromCache, newOffers, searched, onLoadMore, onRefresh } = props;
  // Unseen offers may now be cheaper than the loaded ones: no claim until the user refreshes.
  const lowest = newOffers > 0 ? null : lowestPriceId(items, sort, hasNext);

  return (
    <section className="panel results" aria-labelledby="results-title" aria-busy={loading}>
      <h2 id="results-title">
        Offers {items.length > 0 && <span className="count">{items.length}{hasNext ? '+' : ''}</span>}
        {fromCache && items.length > 0 && <span className="hint"> · cached page</span>}
      </h2>
      {newOffers > 0 && (
        <div className="banner info" role="status">
          {newOffers} new or repriced offer{newOffers === 1 ? '' : 's'} for this route.{' '}
          <button type="button" className="link" onClick={onRefresh}>
            Refresh
          </button>
        </div>
      )}
      {error && (
        <div className="banner error" role="alert">
          {error.message}{' '}
          <button type="button" className="link" onClick={onRefresh}>
            Retry
          </button>
        </div>
      )}
      {!searched && <p className="empty">Search a route to see offers.</p>}
      {searched && !loading && !error && items.length === 0 && (
        <p className="empty">No offers match these filters.</p>
      )}
      <ol className="offers">
        {items.map((offer) => (
          <OfferCard key={offer.id} offer={offer} lowest={offer.id === lowest} />
        ))}
      </ol>
      {loading && (
        <p role="status" className="progress">
          Loading offers…
        </p>
      )}
      {hasNext && !loading && (
        <button type="button" className="load-more" onClick={onLoadMore}>
          Load more
        </button>
      )}
    </section>
  );
}
