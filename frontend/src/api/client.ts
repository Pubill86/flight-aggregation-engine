import type { Airports, Carriers, FlightOffer, Job, Problem, ProviderHealth, SearchFilters, SearchPage } from './types';

/** Empty in development (the Vite proxy) and behind the same origin in Docker Compose. */
const BASE = import.meta.env.VITE_API_BASE ?? '';

/** A non-2xx response; carries the problem detail when the server sent one. */
export class ApiError extends Error {
  readonly status: number;
  readonly problem: Problem;

  constructor(status: number, problem: Problem) {
    super(problem.detail ?? problem.title ?? `HTTP ${status}`);
    this.name = 'ApiError';
    this.status = status;
    this.problem = problem;
  }

  /** The cursor no longer matches the data or filters: the search must restart from the first page. */
  get invalidCursor(): boolean {
    return this.problem.type === '/problems/invalid-cursor';
  }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  let response: Response;
  try {
    response = await fetch(BASE + path, { ...init, headers: { Accept: 'application/json', ...init?.headers } });
  } catch {
    throw new ApiError(0, { title: 'Network error', detail: 'The server could not be reached.' });
  }
  if (!response.ok) {
    let problem: Problem = { status: response.status, title: response.statusText };
    try {
      problem = { ...problem, ...((await response.json()) as Problem) };
    } catch {
      // not a problem+json body: keep the status line
    }
    throw new ApiError(response.status, problem);
  }
  try {
    return (await response.json()) as T;
  } catch {
    // e.g. an HTML page from a proxy or a fallback route
    throw new ApiError(response.status, { title: 'Invalid response', detail: 'The server sent an unreadable response.' });
  }
}

/** Every failure as an ApiError, so the UI can rely on {@code problem}. */
export function toApiError(e: unknown): ApiError {
  if (e instanceof ApiError) return e;
  return new ApiError(0, { title: 'Unexpected error', detail: e instanceof Error ? e.message : String(e) });
}

/** Builds the search query; empty filters are left out and the cursor is passed back unchanged. */
export function searchQuery(filters: SearchFilters, pageSize: number, cursor?: string | null): string {
  const params = new URLSearchParams();
  const add = (key: string, value: string) => {
    if (value.trim() !== '') params.set(key, value.trim());
  };
  add('origin', filters.origin.toUpperCase());
  add('destination', filters.destination.toUpperCase());
  add('departureDate', filters.departureDate);
  add('maxPrice', filters.maxPrice);
  add('carrier', filters.carrier.toUpperCase());
  params.set('sort', filters.sort);
  params.set('pageSize', String(pageSize));
  if (cursor) params.set('cursor', cursor);
  return params.toString();
}

export const api = {
  search: (filters: SearchFilters, pageSize: number, cursor?: string | null, signal?: AbortSignal) =>
    request<SearchPage>(`/api/v1/flights/search?${searchQuery(filters, pageSize, cursor)}`, { signal }),

  offer: (offerId: string) => request<FlightOffer>(`/api/v1/flights/${encodeURIComponent(offerId)}`),

  startAggregation: (origin: string, destination: string, departureDate: string) =>
    request<Job>('/api/v1/aggregation/search', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ origin: origin.toUpperCase(), destination: destination.toUpperCase(), departureDate }),
    }),

  job: (jobId: string) => request<Job>(`/api/v1/aggregation/${encodeURIComponent(jobId)}`),

  providerHealth: () => request<ProviderHealth[]>('/api/v1/providers/health'),

  airports: () => request<Airports>('/api/v1/airports'),
  carriers: () => request<Carriers>('/api/v1/carriers'),

  jobEventsUrl: (jobId: string) => `${BASE}/api/v1/aggregation/${encodeURIComponent(jobId)}/events`,

  changesUrl: (origin: string, destination: string, departureDate: string) => {
    const params = new URLSearchParams();
    if (origin) params.set('origin', origin.toUpperCase());
    if (destination) params.set('destination', destination.toUpperCase());
    if (departureDate) params.set('departureDate', departureDate);
    const query = params.toString();
    return `${BASE}/api/v1/flights/changes${query ? `?${query}` : ''}`;
  },
};
