import type { ApiError } from '../api/client';
import type { ProviderHealth } from '../api/types';

const percent = (rate: number) => (rate < 0 ? '–' : `${rate.toFixed(0)}%`);
const providerName = (id: string) => id.replace(/^mock-/, '').replace(/^./, (c) => c.toUpperCase());

/** Circuit-breaker state per provider. Rates are -1 until a breaker has recorded enough calls. */
export function ProviderHealthPanel({ providers, error }: { providers: ProviderHealth[] | null; error: ApiError | null }) {
  return (
    <section className="panel health" aria-labelledby="health-title">
      <h2 id="health-title">Provider health</h2>
      {error && (
        <p role="alert" className="banner error">
          Health unavailable: {error.message}
        </p>
      )}
      {!providers && !error && (
        <p className="progress" role="status">
          Loading…
        </p>
      )}
      {providers && (
        <ul className="providers">
          {providers.map((p) => (
            <li key={p.provider} className={p.available ? 'up' : 'down'}>
              <span className="dot" aria-hidden="true" />
              <span className="name">{providerName(p.provider)}</span>
              <span className="state">{p.available ? 'Available' : `Unavailable (circuit ${p.circuitState})`}</span>
              <span className="rates">
                failures {percent(p.failureRate)} · slow {percent(p.slowCallRate)}
              </span>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
