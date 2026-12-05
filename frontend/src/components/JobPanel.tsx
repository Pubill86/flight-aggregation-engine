import type { Job, ProviderOutcome } from '../api/types';

const OUTCOME_TEXT: Record<ProviderOutcome['status'], string> = {
  SUCCEEDED: 'Answered',
  FAILED: 'Failed',
  TIMED_OUT: 'Timed out',
};

const providerName = (id: string) => id.replace(/^mock-/, '').replace(/^./, (c) => c.toUpperCase());

/** Progress of the aggregation job, with the partial-results banner driven by `partial` and `providers[]`. */
export function JobPanel({ job }: { job: Job }) {
  const failed = job.providers.filter((p) => p.status !== 'SUCCEEDED');
  const running = job.status === 'PENDING' || job.status === 'RUNNING';

  return (
    <section className="panel job" aria-labelledby="job-title" aria-busy={running}>
      <h2 id="job-title">
        Provider search <span className={`status status-${job.status.toLowerCase()}`}>{job.status}</span>
      </h2>
      {running && (
        <p role="status" className="progress">
          Querying providers for {job.origin} → {job.destination} on {job.departureDate}…
        </p>
      )}
      {job.status === 'PARTIAL' && (
        <p role="alert" className="banner warning">
          Partial results: {failed.map((p) => providerName(p.provider)).join(', ')} did not answer. Showing offers
          from the other providers.
        </p>
      )}
      {job.status === 'FAILED' && (
        <p role="alert" className="banner error">
          No results: {job.failureReason ?? 'the search failed'}.
        </p>
      )}
      {job.providers.length > 0 && (
        <table className="outcomes">
          <caption className="visually-hidden">Provider outcomes</caption>
          <thead>
            <tr>
              <th scope="col">Provider</th>
              <th scope="col">Result</th>
              <th scope="col">Offers</th>
              <th scope="col">Malformed</th>
              <th scope="col">Latency</th>
            </tr>
          </thead>
          <tbody>
            {job.providers.map((p) => (
              <tr key={p.provider}>
                <th scope="row">{providerName(p.provider)}</th>
                <td className={`outcome outcome-${p.status.toLowerCase()}`}>
                  {OUTCOME_TEXT[p.status]}
                  {p.errorCode && ` (${p.errorCode === 'TIMEOUT' ? 'timeout' : 'provider error'})`}
                </td>
                <td>{p.offers}</td>
                <td>{p.malformedRecords}</td>
                <td>{p.latencyMs} ms</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}
