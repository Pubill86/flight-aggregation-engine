import { vi } from 'vitest';
import type { FlightOffer, Job, ProviderHealth, SearchPage } from '../api/types';

/** An EventSource the test drives: it records every instance and lets the test emit events and errors. */
export class FakeEventSource {
  static readonly CONNECTING = 0;
  static readonly OPEN = 1;
  static readonly CLOSED = 2;
  static instances: FakeEventSource[] = [];

  readonly url: string;
  readyState = FakeEventSource.CONNECTING;
  onopen: (() => void) | null = null;
  onerror: (() => void) | null = null;
  private listeners = new Map<string, ((event: MessageEvent<string>) => void)[]>();

  constructor(url: string) {
    this.url = url;
    FakeEventSource.instances.push(this);
  }

  addEventListener(type: string, listener: (event: MessageEvent<string>) => void) {
    this.listeners.set(type, [...(this.listeners.get(type) ?? []), listener]);
  }

  close() {
    this.readyState = FakeEventSource.CLOSED;
  }

  open() {
    this.readyState = FakeEventSource.OPEN;
    this.onopen?.();
  }

  emit(type: string, data: unknown) {
    this.dispatchRaw(type, JSON.stringify(data));
  }

  dispatchRaw(type: string, data: string) {
    const event = new MessageEvent<string>(type, { data });
    this.listeners.get(type)?.forEach((listener) => listener(event));
  }

  fail() {
    this.onerror?.();
  }

  static find(fragment: string): FakeEventSource {
    const found = [...FakeEventSource.instances].reverse().find((s) => s.url.includes(fragment));
    if (!found) throw new Error(`no EventSource for ${fragment}; opened: ${FakeEventSource.instances.map((s) => s.url)}`);
    return found;
  }
}

export function installEventSource() {
  FakeEventSource.instances = [];
  vi.stubGlobal('EventSource', FakeEventSource);
}

type Handler = (url: URL, init?: RequestInit) => Response | Promise<Response>;

export const json = (body: unknown, status = 200, contentType = 'application/json') =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': contentType } });

export const problem = (status: number, type: string, detail: string, extra: object = {}) =>
  json({ type, title: 'Error', status, detail, ...extra }, status, 'application/problem+json');

/** Routes fetch calls by "METHOD /path" to handlers; records every call. */
export function installFetch(routes: Record<string, Handler>) {
  const calls: { method: string; url: URL }[] = [];
  const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = new URL(String(input), 'http://localhost');
    const method = init?.method ?? 'GET';
    calls.push({ method, url });
    const handler = routes[`${method} ${url.pathname}`];
    if (!handler) return problem(404, '/problems/not-found', `no route ${method} ${url.pathname}`);
    return handler(url, init);
  });
  vi.stubGlobal('fetch', fetchMock);
  return calls;
}

export function offer(id: string, amount: string, overrides: Partial<FlightOffer> = {}): FlightOffer {
  return {
    id,
    origin: 'MAD',
    destination: 'JFK',
    departureDate: '2027-01-15',
    legs: [
      {
        carrier: 'IB',
        flightNumber: '6251',
        origin: 'MAD',
        destination: 'JFK',
        departure: '2027-01-15T10:30:00+01:00',
        arrival: '2027-01-15T13:05:00-05:00',
      },
    ],
    fare: { cabin: 'ECONOMY', checkedBags: 1, refundable: false },
    provider: 'mock-alpha',
    basePrice: { amount: '100.00', currency: 'EUR' },
    markup: { amount: '5.00', currency: 'EUR' },
    finalPrice: { amount, currency: 'EUR' },
    offerCount: 2,
    cheapestOfGroup: true,
    ...overrides,
  };
}

export const page = (items: FlightOffer[], nextCursor: string | null = null, fromCache = false): SearchPage => ({
  items,
  nextCursor,
  hasNext: nextCursor !== null,
  fromCache,
});

export function job(status: Job['status'], overrides: Partial<Job> = {}): Job {
  return {
    jobId: 'job-1',
    status,
    partial: status === 'PARTIAL',
    origin: 'MAD',
    destination: 'JFK',
    departureDate: '2027-01-15',
    providers: [],
    offersReceived: 0,
    failureReason: null,
    createdAt: '2027-01-01T00:00:00Z',
    completedAt: null,
    ...overrides,
  };
}

export const HEALTHY: ProviderHealth[] = ['mock-alpha', 'mock-beta', 'mock-gamma'].map((provider) => ({
  provider,
  circuitState: 'CLOSED',
  available: true,
  failureRate: -1,
  slowCallRate: -1,
  bufferedCalls: 0,
  failedCalls: 0,
}));
