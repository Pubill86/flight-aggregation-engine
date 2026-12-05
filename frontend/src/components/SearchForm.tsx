import { useEffect, useState, type FormEvent, type ReactElement } from 'react';
import type { SearchFilters, Sort } from '../api/types';

const AIRPORT = /^[A-Za-z]{3}$/;
const AIRLINE = /^[A-Za-z0-9]{2}$/;
const PRICE = /^\d+(\.\d{1,2})?$/;
const NON_ZERO = /[1-9]/;

export type SearchMode = 'aggregate' | 'stored';

const UNSUPPORTED_AIRPORT = 'Invalid airport code';
const UNSUPPORTED_CARRIER = 'Invalid carrier code';
const ROUTE_FIELDS = ['origin', 'destination'] as const;
const CODE_FIELDS = [...ROUTE_FIELDS, 'carrier'] as const;
type CodeField = (typeof CODE_FIELDS)[number];

interface Props {
  busy: boolean;
  /** Airport codes the engine accepts (`GET /api/v1/airports`); `null` or empty checks formats only. */
  airports?: readonly string[] | null;
  /** Carrier codes the engine accepts (`GET /api/v1/carriers`); `null` or empty checks formats only. */
  carriers?: readonly string[] | null;
  /** Field errors returned by the server (problem detail `errors`). */
  serverErrors?: Record<string, string>;
  onSubmit: (filters: SearchFilters, mode: SearchMode) => void;
}

/** The error for a well-formed airport code that is not in the engine's list, if the list is known. */
function airportError(value: string, airports?: readonly string[] | null): string | undefined {
  const code = value.trim().toUpperCase();
  if (!airports || airports.length === 0 || !AIRPORT.test(code)) return undefined;
  return airports.includes(code) ? undefined : UNSUPPORTED_AIRPORT;
}

/** The error for a well-formed carrier code that is not in the engine's list, if the list is known. */
function carrierError(value: string, carriers?: readonly string[] | null): string | undefined {
  const code = value.trim().toUpperCase();
  if (!carriers || carriers.length === 0 || !AIRLINE.test(code)) return undefined;
  return carriers.includes(code) ? undefined : UNSUPPORTED_CARRIER;
}

/**
 * Early feedback on formats and on the engine's airport and carrier lists; the server remains the authority and
 * applies the same checks.
 */
export function validate(
  filters: SearchFilters,
  mode: SearchMode,
  airports?: readonly string[] | null,
  carriers?: readonly string[] | null,
): Record<string, string> {
  const errors: Record<string, string> = {};
  const needsRoute = mode === 'aggregate';
  for (const field of ROUTE_FIELDS) {
    const value = filters[field].trim();
    if (value === '' ? needsRoute : !AIRPORT.test(value)) errors[field] = 'Three-letter IATA airport code';
    else {
      const unsupported = airportError(value, airports);
      if (unsupported) errors[field] = unsupported;
    }
  }
  if (needsRoute && filters.departureDate === '') errors.departureDate = 'Departure date is required';
  if (filters.maxPrice.trim() !== '' && (!PRICE.test(filters.maxPrice.trim()) || !NON_ZERO.test(filters.maxPrice))) {
    errors.maxPrice = 'Positive amount, up to two decimals';
  }
  if (filters.carrier.trim() !== '' && !AIRLINE.test(filters.carrier.trim())) {
    errors.carrier = 'Two-character IATA airline code';
  } else {
    const unsupported = carrierError(filters.carrier, carriers);
    if (unsupported) errors.carrier = unsupported;
  }
  return errors;
}

export const EMPTY_FILTERS: SearchFilters = {
  origin: '',
  destination: '',
  departureDate: '',
  maxPrice: '',
  carrier: '',
  sort: 'PRICE_ASC',
};

export function SearchForm({ busy, airports, carriers, serverErrors = {}, onSubmit }: Props) {
  const [filters, setFilters] = useState<SearchFilters>(EMPTY_FILTERS);
  const [errors, setErrors] = useState<Record<string, string>>({});
  // Server errors of route fields edited or swapped since the last submit: they describe the previous values.
  const [dismissed, setDismissed] = useState<Record<string, string>>({});
  const current = Object.fromEntries(Object.entries(serverErrors).filter(([f, message]) => dismissed[f] !== message));
  const shown = { ...current, ...errors };

  const set = (field: keyof SearchFilters) => (value: string) => setFilters((f) => ({ ...f, [field]: value }));

  const dismissServer = (...fields: CodeField[]) =>
    setDismissed((d) => ({ ...d, ...Object.fromEntries(fields.flatMap((f) => (serverErrors[f] ? [[f, serverErrors[f]]] : []))) }));

  const codeError = (field: CodeField, value: string) =>
    field === 'carrier' ? carrierError(value, carriers) : airportError(value, airports);

  /** Re-checks a code field while it is typed: an unsupported code is flagged as soon as it is complete. */
  const setCode = (field: CodeField) => (value: string) => {
    set(field)(value);
    dismissServer(field);
    const unsupported = codeError(field, value);
    setErrors(({ [field]: _previous, ...rest }) => (unsupported ? { ...rest, [field]: unsupported } : rest));
  };

  // Codes typed before a list arrived are checked once it does.
  const { origin, destination, carrier } = filters;
  useEffect(() => {
    const values = { origin, destination, carrier };
    setErrors((e) => {
      const next = { ...e };
      for (const field of CODE_FIELDS) {
        const unsupported = codeError(field, values[field]);
        if (unsupported) next[field] = unsupported;
        else if (next[field] === UNSUPPORTED_AIRPORT || next[field] === UNSUPPORTED_CARRIER) delete next[field];
      }
      return CODE_FIELDS.every((f) => next[f] === e[f]) ? e : next;
    });
  }, [airports, carriers, origin, destination, carrier]);

  const swap = () => {
    setFilters((f) => ({ ...f, origin: f.destination, destination: f.origin }));
    dismissServer('origin', 'destination');
    setErrors(({ origin, destination, ...rest }) => ({
      ...rest,
      ...(destination ? { origin: destination } : {}),
      ...(origin ? { destination: origin } : {}),
    }));
  };

  const submit = (mode: SearchMode) => (event?: FormEvent) => {
    event?.preventDefault();
    const found = validate(filters, mode, airports, carriers);
    setErrors(found);
    if (Object.keys(found).length > 0) return;
    // Only a request that reaches the server replaces its errors; until then dismissed ones stay hidden.
    setDismissed({});
    onSubmit(filters, mode);
  };

  const field = (name: keyof SearchFilters, label: string, input: ReactElement) => (
    <div className="field">
      <label htmlFor={name}>{label}</label>
      {input}
      {shown[name] && (
        <span className="field-error" id={`${name}-error`} role="alert">
          {shown[name]}
        </span>
      )}
    </div>
  );

  const text = (
    name: keyof SearchFilters,
    placeholder: string,
    maxLength?: number,
    onChange: (value: string) => void = set(name),
  ) => (
    <input
      id={name}
      name={name}
      value={filters[name]}
      placeholder={placeholder}
      maxLength={maxLength}
      autoComplete="off"
      aria-invalid={shown[name] ? true : undefined}
      aria-describedby={shown[name] ? `${name}-error` : undefined}
      onChange={(e) => onChange(e.target.value)}
    />
  );

  return (
    <form className="search-form" onSubmit={submit('aggregate')} noValidate aria-label="Flight search">
      <div className="route">
        {field('origin', 'Origin', text('origin', 'MAD', 3, setCode('origin')))}
        <button
          type="button"
          className="swap secondary"
          aria-label="Swap origin and destination"
          title="Swap origin and destination"
          onClick={swap}
        >
          <span aria-hidden="true">⇄</span>
        </button>
        {field('destination', 'Destination', text('destination', 'JFK', 3, setCode('destination')))}
      </div>
      {field(
        'departureDate',
        'Departure date',
        <input
          id="departureDate"
          type="date"
          value={filters.departureDate}
          aria-invalid={shown.departureDate ? true : undefined}
          aria-describedby={shown.departureDate ? "departureDate-error" : undefined}
          onChange={(e) => set('departureDate')(e.target.value)}
        />,
      )}
      {field('maxPrice', 'Max price', text('maxPrice', 'Any'))}
      {field('carrier', 'Carrier', text('carrier', 'Any', 2, setCode('carrier')))}
      {field(
        'sort',
        'Sort',
        <select id="sort" value={filters.sort} onChange={(e) => set('sort')(e.target.value as Sort)}>
          <option value="PRICE_ASC">Price, lowest first</option>
          <option value="PRICE_DESC">Price, highest first</option>
        </select>,
      )}
      <div className="actions">
        <button type="submit" disabled={busy}>
          Search providers
        </button>
        <button type="button" className="secondary" disabled={busy} onClick={() => submit('stored')()}>
          Filter stored offers
        </button>
      </div>
    </form>
  );
}
