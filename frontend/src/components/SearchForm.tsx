import { useState, type FormEvent, type ReactElement } from 'react';
import type { SearchFilters, Sort } from '../api/types';

const AIRPORT = /^[A-Za-z]{3}$/;
const AIRLINE = /^[A-Za-z0-9]{2}$/;
const PRICE = /^\d+(\.\d{1,2})?$/;
const NON_ZERO = /[1-9]/;

export type SearchMode = 'aggregate' | 'stored';

interface Props {
  busy: boolean;
  /** Field errors returned by the server (problem detail `errors`). */
  serverErrors?: Record<string, string>;
  onSubmit: (filters: SearchFilters, mode: SearchMode) => void;
}

/** Checks formats only, to give early feedback; the server remains the authority. */
export function validate(filters: SearchFilters, mode: SearchMode): Record<string, string> {
  const errors: Record<string, string> = {};
  const needsRoute = mode === 'aggregate';
  for (const field of ['origin', 'destination'] as const) {
    const value = filters[field].trim();
    if (value === '' ? needsRoute : !AIRPORT.test(value)) errors[field] = 'Three-letter IATA airport code';
  }
  if (needsRoute && filters.departureDate === '') errors.departureDate = 'Departure date is required';
  if (filters.maxPrice.trim() !== '' && (!PRICE.test(filters.maxPrice.trim()) || !NON_ZERO.test(filters.maxPrice))) {
    errors.maxPrice = 'Positive amount, up to two decimals';
  }
  if (filters.carrier.trim() !== '' && !AIRLINE.test(filters.carrier.trim())) {
    errors.carrier = 'Two-character IATA airline code';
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

export function SearchForm({ busy, serverErrors = {}, onSubmit }: Props) {
  const [filters, setFilters] = useState<SearchFilters>(EMPTY_FILTERS);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const shown = { ...serverErrors, ...errors };

  const set = (field: keyof SearchFilters) => (value: string) => setFilters((f) => ({ ...f, [field]: value }));

  const submit = (mode: SearchMode) => (event?: FormEvent) => {
    event?.preventDefault();
    const found = validate(filters, mode);
    setErrors(found);
    if (Object.keys(found).length === 0) onSubmit(filters, mode);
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

  const text = (name: keyof SearchFilters, placeholder: string, maxLength?: number) => (
    <input
      id={name}
      name={name}
      value={filters[name]}
      placeholder={placeholder}
      maxLength={maxLength}
      autoComplete="off"
      aria-invalid={shown[name] ? true : undefined}
      aria-describedby={shown[name] ? `${name}-error` : undefined}
      onChange={(e) => set(name)(e.target.value)}
    />
  );

  return (
    <form className="search-form" onSubmit={submit('aggregate')} noValidate aria-label="Flight search">
      {field('origin', 'Origin', text('origin', 'MAD', 3))}
      {field('destination', 'Destination', text('destination', 'JFK', 3))}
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
      {field('carrier', 'Carrier', text('carrier', 'Any', 2))}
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
