import { useCallback, useRef, useState } from 'react';
import { api, ApiError, toApiError } from '../api/client';
import type { FlightOffer, Money, OfferChange, SearchFilters } from '../api/types';
import { compareDecimal } from '../format';

export const PAGE_SIZE = 20;

/** An offer as displayed: live changes mark it instead of re-sorting the list under the user. */
export interface DisplayedOffer extends FlightOffer {
  previousPrice?: Money;
  removed?: boolean;
}

export interface SearchState {
  filters: SearchFilters | null;
  items: DisplayedOffer[];
  nextCursor: string | null;
  hasNext: boolean;
  fromCache: boolean;
  loading: boolean;
  error: ApiError | null;
  /** Offers created or repriced into the loaded range after the list was loaded; a refresh shows them. */
  newOffers: number;
}

const INITIAL: SearchState = {
  filters: null,
  items: [],
  nextCursor: null,
  hasNext: false,
  fromCache: false,
  loading: false,
  error: null,
  newOffers: 0,
};

/**
 * Whether a created offer would appear among the offers already loaded. Changes for offers on pages not yet
 * loaded (including those raised just after a reload) are not announced: "load more" reaches them anyway.
 */
function withinLoadedRange(s: SearchState, change: OfferChange): boolean {
  const price = change.newPrice;
  if (!price) return true;
  // The stream filters by route only: apply the max-price filter here. The carrier is not in the event.
  const maxPrice = s.filters?.maxPrice.trim();
  if (maxPrice && compareDecimal(price.amount, maxPrice) > 0) return false;
  const last = s.items[s.items.length - 1];
  if (!s.hasNext || !last) return true;
  if (last.finalPrice.currency !== price.currency) return true; // cannot be placed: announce it
  const order = compareDecimal(price.amount, last.finalPrice.amount);
  return s.filters?.sort === 'PRICE_DESC' ? order >= 0 : order <= 0;
}

/** Keyset pagination with "load more": the cursor is opaque and only passed back to the server (ADR-0004). */
export function useFlightSearch() {
  const [state, setState] = useState<SearchState>(INITIAL);
  const inFlight = useRef<AbortController | null>(null);

  const fetchPage = useCallback(async (filters: SearchFilters, cursor: string | null) => {
    inFlight.current?.abort();
    const controller = new AbortController();
    inFlight.current = controller;
    setState((s) => ({ ...s, filters, loading: true, error: null, ...(cursor ? {} : { items: [], newOffers: 0 }) }));
    try {
      const page = await api.search(filters, PAGE_SIZE, cursor, controller.signal);
      if (controller.signal.aborted) return;
      setState((s) => {
        // An offer can move between pages when its price changes (accepted semantics): keep the first copy.
        const seen = new Set(cursor ? s.items.map((i) => i.id) : []);
        const fresh = page.items.filter((i) => !seen.has(i.id));
        return {
          ...s,
          items: cursor ? [...s.items, ...fresh] : fresh,
          nextCursor: page.nextCursor,
          hasNext: page.hasNext,
          fromCache: page.fromCache,
          loading: false,
        };
      });
    } catch (e) {
      if (controller.signal.aborted) return;
      const error = toApiError(e);
      if (cursor && error instanceof ApiError && error.invalidCursor) {
        // The cursor no longer matches: restart from the first page, as the server asks.
        void fetchPage(filters, null);
        return;
      }
      setState((s) => ({ ...s, loading: false, error }));
    }
  }, []);

  const search = useCallback((filters: SearchFilters) => fetchPage(filters, null), [fetchPage]);

  const loadMore = useCallback(() => {
    if (state.filters && state.nextCursor && !state.loading) void fetchPage(state.filters, state.nextCursor);
  }, [fetchPage, state.filters, state.nextCursor, state.loading]);

  const refresh = useCallback(() => {
    if (state.filters) void fetchPage(state.filters, null);
  }, [fetchPage, state.filters]);

  /** Applies a live change to the loaded list. */
  const applyChange = useCallback((change: OfferChange) => {
    setState((s) => {
      const index = s.items.findIndex((i) => i.id === change.offerId);
      if (index < 0) {
        // An unloaded offer whose new price would put it among the loaded ones changes what the user sees.
        const relevant = change.type !== 'REMOVED' && withinLoadedRange(s, change);
        return relevant ? { ...s, newOffers: s.newOffers + 1 } : s;
      }
      const items = [...s.items];
      const current = items[index]!;
      // Offer ids are derived from the itinerary and fare, so a removed offer can be created again.
      items[index] =
        change.type === 'REMOVED'
          ? { ...current, removed: true }
          : {
              ...current,
              removed: false,
              finalPrice: change.newPrice ?? current.finalPrice,
              previousPrice: current.removed ? undefined : current.finalPrice,
            };
      return { ...s, items };
    });
  }, []);

  return { ...state, search, loadMore, refresh, applyChange };
}
