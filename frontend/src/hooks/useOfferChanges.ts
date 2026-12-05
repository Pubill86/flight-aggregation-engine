import { useEffect, useRef, useState } from 'react';
import { api } from '../api/client';
import { eventData } from '../api/events';
import type { OfferChange } from '../api/types';

export type Connection = 'idle' | 'connecting' | 'open' | 'reconnecting' | 'closed';

const REMEMBERED_IDS = 1000;
/** Back-off before reopening a stream the server refused (e.g. 503 at the stream cap, ADR-0008). */
export const REOPEN_MS = [3_000, 6_000, 12_000, 30_000] as const;

/**
 * Follows live offer changes for a route over SSE. Delivery is at least once, so changes are de-duplicated by
 * {@code changeId}. The browser retries a dropped connection by itself, but not a refused one (any non-200
 * answer): the hook then reopens the stream after a growing delay. Changes missed while disconnected are not
 * replayed, so {@code onReconnect} lets the caller re-query after every reconnect.
 */
export function useOfferChanges(
  route: { origin: string; destination: string; departureDate: string } | null,
  onChange: (change: OfferChange) => void,
  onReconnect?: () => void,
): Connection {
  const [connection, setConnection] = useState<Connection>('idle');
  const handlers = useRef({ onChange, onReconnect });
  handlers.current = { onChange, onReconnect };

  const key = route ? `${route.origin}|${route.destination}|${route.departureDate}` : null;

  useEffect(() => {
    if (!route) {
      setConnection('idle');
      return;
    }
    const url = api.changesUrl(route.origin, route.destination, route.departureDate);
    const seen = new Set<string>();
    let opened = false;
    let attempts = 0;
    let source: EventSource | null = null;
    let timer: ReturnType<typeof setTimeout> | undefined;

    const connect = () => {
      const current = new EventSource(url);
      source = current;
      current.onopen = () => {
        if (opened) handlers.current.onReconnect?.();
        opened = true;
        attempts = 0;
        setConnection('open');
      };
      current.onerror = () => {
        if (current.readyState !== EventSource.CLOSED) {
          setConnection('reconnecting'); // the browser retries by itself
          return;
        }
        current.close();
        setConnection('closed');
        const delay = REOPEN_MS[Math.min(attempts, REOPEN_MS.length - 1)];
        attempts++;
        opened = true; // whatever was missed meanwhile, the next open must re-query
        timer = setTimeout(connect, delay);
      };
      current.addEventListener('offer-change', (event) => {
        const change = eventData<OfferChange>(event);
        if (!change || seen.has(change.changeId)) return;
        seen.add(change.changeId);
        if (seen.size > REMEMBERED_IDS) seen.delete(seen.values().next().value as string);
        handlers.current.onChange(change);
      });
    };

    setConnection('connecting');
    connect();
    return () => {
      clearTimeout(timer);
      source?.close();
    };
    // The route object changes identity on every render; its key decides when to reconnect.
  }, [key]);

  return connection;
}
