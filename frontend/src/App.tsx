import { useCallback, useEffect, useRef } from 'react';
import type { SearchFilters } from './api/types';
import { JobPanel } from './components/JobPanel';
import { ProviderHealthPanel } from './components/ProviderHealthPanel';
import { ResultsList } from './components/ResultsList';
import { SearchForm, type SearchMode } from './components/SearchForm';
import { isFinal, useAggregationJob } from './hooks/useAggregationJob';
import { useFlightSearch } from './hooks/useFlightSearch';
import { useOfferChanges, type Connection } from './hooks/useOfferChanges';
import { useAirports, useCarriers } from './hooks/useSupportedCodes';
import { useProviderHealth } from './hooks/useProviderHealth';

const CONNECTION_TEXT: Record<Connection, string> = {
  idle: 'Live updates off',
  connecting: 'Connecting…',
  open: 'Live',
  reconnecting: 'Reconnecting…',
  closed: 'Live updates unavailable',
};

/**
 * Searching providers starts an aggregation job, shows the offers already stored for the route at once, and reloads
 * them when the job reaches a final status. Live offer changes for the route are applied to the loaded list.
 */
export function App() {
  const aggregation = useAggregationJob();
  const search = useFlightSearch();
  const health = useProviderHealth();
  const airports = useAirports();
  const carriers = useCarriers();
  const reloadHealth = health.reload;

  const { filters, refresh, applyChange } = search;
  const route = filters && filters.origin && filters.destination ? filters : null;
  const connection = useOfferChanges(route, applyChange, refresh);

  // Reload the results once per job, when it reaches a final status.
  const reloadedFor = useRef<string | null>(null);
  const job = aggregation.job;
  useEffect(() => {
    if (job && isFinal(job) && reloadedFor.current !== job.jobId) {
      reloadedFor.current = job.jobId;
      refresh();
      reloadHealth();
    }
  }, [job, refresh, reloadHealth]);

  const submit = useCallback(
    (next: SearchFilters, mode: SearchMode) => {
      void search.search(next);
      if (mode === 'aggregate') void aggregation.start(next.origin, next.destination, next.departureDate);
    },
    [search, aggregation],
  );

  // A job that can no longer be followed (error) must not lock the form.
  const busy = aggregation.starting || (job !== null && !isFinal(job) && aggregation.error === null);
  const serverErrors = { ...search.error?.problem.errors, ...aggregation.error?.problem.errors };

  return (
    <div className="app">
      <header>
        <h1>Flight offers</h1>
        <span className={`live live-${connection}`} role="status" aria-live="polite">
          {CONNECTION_TEXT[connection]}
        </span>
      </header>
      <main>
        <SearchForm busy={busy} airports={airports} carriers={carriers} serverErrors={serverErrors} onSubmit={submit} />
        {aggregation.error && (
          <p role="alert" className="banner error">
            {aggregation.error.problem.type === '/problems/capacity-exhausted'
              ? 'The search service is busy. Try again in a few seconds.'
              : aggregation.job
                ? `The provider search could not be followed: ${aggregation.error.message}`
                : `The provider search could not start: ${aggregation.error.message}`}
          </p>
        )}
        <div className="layout">
          <div className="main-column">
            {job && <JobPanel job={job} />}
            <ResultsList
              items={search.items}
              sort={filters?.sort ?? 'PRICE_ASC'}
              loading={search.loading}
              error={search.error}
              hasNext={search.hasNext}
              fromCache={search.fromCache}
              newOffers={search.newOffers}
              searched={filters !== null}
              onLoadMore={search.loadMore}
              onRefresh={refresh}
            />
          </div>
          <aside>
            <ProviderHealthPanel providers={health.providers} error={health.error} />
          </aside>
        </div>
      </main>
    </div>
  );
}
