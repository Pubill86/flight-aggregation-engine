// JSON representations of the REST API, matching ADR-0008 and /v3/api-docs.

/** Amounts are plain decimal strings at the scale the server produced: display them, never compute with them. */
export interface Money {
  amount: string;
  currency: string;
}

export interface Leg {
  carrier: string;
  flightNumber: string;
  origin: string;
  destination: string;
  departure: string;
  arrival: string;
}

export interface Fare {
  cabin: string;
  checkedBags: number;
  refundable: boolean;
}

export interface FlightOffer {
  id: string;
  origin: string;
  destination: string;
  departureDate: string;
  legs: Leg[];
  fare: Fare;
  provider: string;
  basePrice: Money;
  markup: Money;
  finalPrice: Money;
  offerCount: number;
  cheapestOfGroup: boolean;
}

export interface SearchPage {
  items: FlightOffer[];
  nextCursor: string | null;
  hasNext: boolean;
  fromCache: boolean;
}

export type JobStatus = 'PENDING' | 'RUNNING' | 'COMPLETED' | 'PARTIAL' | 'FAILED';
export const FINAL_STATUSES: readonly JobStatus[] = ['COMPLETED', 'PARTIAL', 'FAILED'];

export interface ProviderOutcome {
  provider: string;
  status: 'SUCCEEDED' | 'FAILED' | 'TIMED_OUT';
  offers: number;
  malformedRecords: number;
  latencyMs: number;
  errorCode: 'TIMEOUT' | 'PROVIDER_ERROR' | null;
}

export interface Job {
  jobId: string;
  status: JobStatus;
  partial: boolean;
  origin: string;
  destination: string;
  departureDate: string;
  providers: ProviderOutcome[];
  offersReceived: number;
  failureReason: string | null;
  createdAt: string;
  completedAt: string | null;
}

export interface OfferChange {
  changeId: string;
  type: 'CREATED' | 'UPDATED' | 'REMOVED';
  offerId: string;
  origin: string;
  destination: string;
  departureDate: string;
  firstDepartureAt: string;
  previousPrice: Money | null;
  newPrice: Money | null;
}

/** Airports accepted as origin or destination; empty when the engine accepts any IATA code. */
export interface Airports {
  airports: string[];
}

/** Carriers accepted as the search filter; empty when the engine accepts any IATA airline code. */
export interface Carriers {
  carriers: string[];
}

export interface ProviderHealth {
  provider: string;
  circuitState: string;
  available: boolean;
  failureRate: number;
  slowCallRate: number;
  bufferedCalls: number;
  failedCalls: number;
}

export type Sort = 'PRICE_ASC' | 'PRICE_DESC';

export interface SearchFilters {
  origin: string;
  destination: string;
  departureDate: string;
  maxPrice: string;
  carrier: string;
  sort: Sort;
}

/** RFC 9457 problem detail. */
export interface Problem {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  errors?: Record<string, string>;
  jobId?: string;
}
