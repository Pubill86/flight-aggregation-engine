import { StrictMode } from 'react';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';
import type { OfferChange } from './api/types';
import { EMPTY_RELOAD_DELAY_MS } from './hooks/useFlightSearch';
import { FakeEventSource, HEALTHY, installEventSource, installFetch, job, json, offer, page, problem } from './test/fakes';

const RESULTS = [offer('o-1', '210.00'), offer('o-2', '345.50', { provider: 'mock-gamma' })];

async function searchProviders() {
  const user = userEvent.setup();
  await user.type(screen.getByLabelText('Origin'), 'MAD');
  await user.type(screen.getByLabelText('Destination'), 'JFK');
  await user.type(screen.getByLabelText('Departure date'), '2027-01-15');
  await user.click(screen.getByRole('button', { name: 'Search providers' }));
  return user;
}

const offerItem = (id: string) => screen.getByTestId(`offer-${id}`);

const change = (type: OfferChange['type'], offerId: string, newPrice: string | null, changeId = `c-${Math.random()}`): OfferChange => ({
  changeId,
  type,
  offerId,
  origin: 'MAD',
  destination: 'JFK',
  departureDate: '2027-01-15',
  firstDepartureAt: '2027-01-15T09:30:00Z',
  previousPrice: null,
  newPrice: newPrice ? { amount: newPrice, currency: 'EUR' } : null,
});

beforeEach(() => installEventSource());
afterEach(() => vi.unstubAllGlobals());

describe('provider search', () => {
  it('follows the job over SSE, shows the partial-results banner and reloads the offers when the job ends', async () => {
    const searches: number[] = [];
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'POST /api/v1/aggregation/search': () => json(job('PENDING'), 202),
      'GET /api/v1/flights/search': () => {
        searches.push(1);
        return json(page(searches.length === 1 ? [] : RESULTS));
      },
    });
    render(<App />);
    await searchProviders();

    await waitFor(() => expect(screen.getByText('No offers match these filters.')).toBeInTheDocument());
    const events = FakeEventSource.find('/aggregation/job-1/events');
    act(() => events.emit('job', job('RUNNING')));
    expect(screen.getByRole('button', { name: 'Search providers' })).toBeDisabled();

    act(() =>
      events.emit(
        'job',
        job('PARTIAL', {
          providers: [
            { provider: 'mock-alpha', status: 'SUCCEEDED', offers: 4, malformedRecords: 1, latencyMs: 120, errorCode: null },
            { provider: 'mock-beta', status: 'TIMED_OUT', offers: 0, malformedRecords: 0, latencyMs: 12000, errorCode: 'TIMEOUT' },
          ],
        }),
      ),
    );

    expect(screen.getByText(/Partial results: Beta did not answer/)).toBeInTheDocument();
    expect(screen.getByRole('row', { name: /Beta/ })).toHaveTextContent('Timed out (timeout)');
    expect(events.readyState).toBe(FakeEventSource.CLOSED);
    await waitFor(() => expect(offerItem('o-1')).toBeInTheDocument());
    expect(searches).toHaveLength(2);
    expect(screen.getByRole('button', { name: 'Search providers' })).toBeEnabled();
  });

  it('ignores a job state older than the one shown', async () => {
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'POST /api/v1/aggregation/search': () => json(job('PENDING'), 202),
      'GET /api/v1/flights/search': () => json(page([])),
    });
    render(<App />);
    await searchProviders();
    const events = FakeEventSource.find('/events');
    act(() => events.emit('job', job('RUNNING')));
    act(() => events.emit('job', job('PENDING')));
    expect(screen.getByRole('heading', { name: /Provider search/ })).toHaveTextContent('RUNNING');
  });

  it('falls back to polling the job when the stream fails', async () => {
    let polls = 0;
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'POST /api/v1/aggregation/search': () => json(job('PENDING'), 202),
      'GET /api/v1/flights/search': () => json(page([])),
      'GET /api/v1/aggregation/job-1': () => {
        polls++;
        return json(job('COMPLETED'));
      },
    });
    render(<App />);
    await searchProviders();
    vi.useFakeTimers(); // the polling interval starts when the stream fails
    try {
      act(() => FakeEventSource.find('/events').fail());
      expect(polls).toBe(0);
      await act(() => vi.advanceTimersByTimeAsync(2000));
    } finally {
      vi.useRealTimers();
    }

    await waitFor(() => expect(screen.getByRole('heading', { name: /Provider search/ })).toHaveTextContent('COMPLETED'));
    expect(polls).toBe(1);
  });

  it('unlocks the form and explains when the job can no longer be followed', async () => {
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'POST /api/v1/aggregation/search': () => json(job('PENDING'), 202),
      'GET /api/v1/flights/search': () => json(page([])),
      'GET /api/v1/aggregation/job-1': () => problem(404, '/problems/not-found', 'no job job-1'),
    });
    render(<App />);
    await searchProviders();
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      act(() => FakeEventSource.find('/events').fail());
      await act(() => vi.advanceTimersByTimeAsync(2000));
    } finally {
      vi.useRealTimers();
    }

    expect(await screen.findByText('The provider search could not be followed: no job job-1')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Search providers' })).toBeEnabled();
  });

  it('shows a failed job without the partial-results banner and allows a new search', async () => {
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'POST /api/v1/aggregation/search': () => json(job('PENDING'), 202),
      'GET /api/v1/flights/search': () => json(page([])),
    });
    render(<App />);
    await searchProviders();
    const failed = { provider: 'mock-alpha', status: 'FAILED', offers: 0, malformedRecords: 0, latencyMs: 80, errorCode: 'PROVIDER_ERROR' } as const;
    act(() =>
      FakeEventSource.find('/events').emit(
        'job',
        job('FAILED', { failureReason: 'no provider answered', providers: [failed, { ...failed, provider: 'mock-beta' }] }),
      ),
    );

    expect(screen.getByText('No results: no provider answered.')).toBeInTheDocument();
    expect(screen.queryByText(/Partial results/)).not.toBeInTheDocument();
    expect(screen.getByRole('row', { name: /Beta/ })).toHaveTextContent('Failed (provider error)');
    expect(screen.getByRole('button', { name: 'Search providers' })).toBeEnabled();
  });

  it('sends every filter with the search', async () => {
    const calls = installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'POST /api/v1/aggregation/search': () => json(job('COMPLETED'), 202),
      'GET /api/v1/flights/search': () => json(page([])),
    });
    render(<App />);
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Max price'), '400');
    await user.type(screen.getByLabelText('Carrier'), 'ib');
    await user.selectOptions(screen.getByLabelText('Sort'), 'PRICE_DESC');
    await searchProviders();

    await waitFor(() => expect(calls.some((c) => c.url.pathname === '/api/v1/flights/search')).toBe(true));
    const query = Object.fromEntries(calls.find((c) => c.url.pathname === '/api/v1/flights/search')!.url.searchParams);
    expect(query).toEqual({
      origin: 'MAD',
      destination: 'JFK',
      departureDate: '2027-01-15',
      maxPrice: '400',
      carrier: 'IB',
      sort: 'PRICE_DESC',
      pageSize: '20',
    });
  });

  it('tells the user to retry when aggregation capacity is exhausted', async () => {
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'POST /api/v1/aggregation/search': () =>
        problem(503, '/problems/capacity-exhausted', 'retry later', { jobId: 'job-1' }),
      'GET /api/v1/flights/search': () => json(page([])),
    });
    render(<App />);
    await searchProviders();
    expect(await screen.findByText('The search service is busy. Try again in a few seconds.')).toBeInTheDocument();
  });
});

describe('results', () => {
  it('shows final prices, marks the lowest one and pages with the opaque cursor', async () => {
    const calls = installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'GET /api/v1/flights/search': (url) =>
        url.searchParams.get('cursor') === 'next+1'
          ? json(page([offer('o-3', '120.00'), offer('o-2', '345.50')]))
          : json(page(RESULTS, 'next+1', true)),
    });
    render(<App />);
    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: 'Filter stored offers' }));

    await waitFor(() => expect(offerItem('o-1')).toBeInTheDocument());
    expect(within(offerItem('o-1')).getByLabelText('Final price')).toHaveTextContent('210.00 EUR');
    expect(within(offerItem('o-1')).getByText('Lowest price')).toBeInTheDocument();
    expect(within(offerItem('o-1')).getByText('Cheapest of 2 quotes')).toBeInTheDocument();
    expect(screen.getByText(/cached page/)).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Load more' }));
    await waitFor(() => expect(offerItem('o-3')).toBeInTheDocument());
    expect(screen.getAllByTestId('offer-o-2')).toHaveLength(1); // moved between pages: shown once
    expect(within(offerItem('o-3')).getByText('Lowest price')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Load more' })).not.toBeInTheDocument();
    expect(calls.at(-1)?.url.searchParams.get('cursor')).toBe('next+1');
  });

  it('restarts from the first page when the server rejects the cursor', async () => {
    let firstPages = 0;
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'GET /api/v1/flights/search': (url) => {
        if (url.searchParams.has('cursor')) return problem(400, '/problems/invalid-cursor', 'restart the search');
        firstPages++;
        return json(page(RESULTS, 'stale'));
      },
    });
    render(<App />);
    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: 'Filter stored offers' }));
    await waitFor(() => expect(offerItem('o-1')).toBeInTheDocument());
    await user.click(screen.getByRole('button', { name: 'Load more' }));

    await waitFor(() => expect(firstPages).toBe(2));
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('shows a search error with a retry', async () => {
    let fail = true;
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'GET /api/v1/flights/search': () =>
        fail ? problem(500, '/problems/internal-error', 'internal error') : json(page(RESULTS)),
    });
    render(<App />);
    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: 'Filter stored offers' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('internal error');

    fail = false;
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(offerItem('o-1')).toBeInTheDocument());
  });
});

const searches = (calls: { url: URL }[]) => calls.filter((c) => c.url.pathname === '/api/v1/flights/search').length;

describe('live updates', () => {
  async function loaded() {
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'POST /api/v1/aggregation/search': () => json(job('COMPLETED'), 202),
      'GET /api/v1/flights/search': () => json(page(RESULTS)),
    });
    render(<App />);
    await searchProviders();
    await waitFor(() => expect(offerItem('o-1')).toBeInTheDocument());
    const changes = FakeEventSource.find('/flights/changes');
    expect(changes.url).toContain('origin=MAD&destination=JFK&departureDate=2027-01-15');
    act(() => changes.open());
    return changes;
  }

  it('updates a price in place, once per change id', async () => {
    const changes = await loaded();
    expect(screen.getByText('Live')).toBeInTheDocument();

    const update = change('UPDATED', 'o-2', '199.90', 'c-1');
    act(() => changes.emit('offer-change', update));
    act(() => changes.emit('offer-change', { ...update, newPrice: { amount: '999.00', currency: 'EUR' } })); // duplicate

    expect(within(offerItem('o-2')).getByLabelText('Final price')).toHaveTextContent('199.90 EUR');
    expect(within(offerItem('o-2')).getByText(/was 345.50 EUR/)).toBeInTheDocument();
    expect(within(offerItem('o-2')).getByText('Lowest price')).toBeInTheDocument();
  });

  it('marks removed offers and announces new ones', async () => {
    const changes = await loaded();
    act(() => changes.emit('offer-change', change('REMOVED', 'o-1', null)));
    expect(within(offerItem('o-1')).getByText('No longer available')).toBeInTheDocument();
    expect(within(offerItem('o-2')).getByText('Lowest price')).toBeInTheDocument();

    act(() => changes.emit('offer-change', change('CREATED', 'o-9', '99.00')));
    expect(screen.getByText(/1 new or repriced offer for this route/)).toBeInTheDocument();
    expect(screen.queryByText('Lowest price')).not.toBeInTheDocument(); // the new offer may be cheaper
  });

  it('loads the offers ingested after the job ended when the list is still empty, once per burst', async () => {
    let ingested = false;
    const calls = installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'POST /api/v1/aggregation/search': () => json(job('COMPLETED'), 202),
      // the job ends when its batches are published; ingestion may write them a moment later
      'GET /api/v1/flights/search': () => json(page(ingested ? RESULTS : [])),
    });
    render(<App />);
    await searchProviders();
    await waitFor(() => expect(screen.getByText('No offers match these filters.')).toBeInTheDocument());
    const changes = FakeEventSource.find('/flights/changes');
    act(() => changes.open());
    await waitFor(() => expect(screen.getByText('No offers match these filters.')).toBeInTheDocument());
    const before = searches(calls);

    ingested = true;
    act(() => changes.emit('offer-change', change('CREATED', 'o-1', '199.00', 'c-1')));
    act(() => changes.emit('offer-change', change('CREATED', 'o-2', '345.50', 'c-2')));

    await waitFor(() => expect(offerItem('o-1')).toBeInTheDocument());
    expect(screen.queryByText(/new or repriced offer/)).not.toBeInTheDocument();
    expect(searches(calls) - before).toBe(1);
  });

  describe('empty-list reload', () => {
    const pastReloadDelay = () => act(() => new Promise((r) => setTimeout(r, EMPTY_RELOAD_DELAY_MS + 100)));

    async function emptyList(maxPrice = '', fail = false) {
      const calls = installFetch({
        'GET /api/v1/providers/health': () => json(HEALTHY),
        'GET /api/v1/flights/search': () =>
          fail ? problem(500, '/problems/internal-error', 'internal error') : json(page([])),
      });
      const view = render(<App />);
      const user = userEvent.setup();
      await user.type(screen.getByLabelText('Origin'), 'MAD');
      await user.type(screen.getByLabelText('Destination'), 'JFK');
      if (maxPrice) await user.type(screen.getByLabelText('Max price'), maxPrice);
      await user.click(screen.getByRole('button', { name: 'Filter stored offers' }));
      if (fail) expect(await screen.findByRole('alert')).toHaveTextContent('internal error');
      else await waitFor(() => expect(screen.getByText('No offers match these filters.')).toBeInTheDocument());
      return { calls, view, user, changes: FakeEventSource.find('/flights/changes'), before: searches(calls) };
    }

    it('does not reload for a removed offer or one above the max price', async () => {
      const { calls, changes, before } = await emptyList('400');
      act(() => changes.emit('offer-change', change('REMOVED', 'o-1', null)));
      act(() => changes.emit('offer-change', change('CREATED', 'o-8', '400.01')));
      await pastReloadDelay();
      expect(searches(calls)).toBe(before);
      expect(screen.queryByText(/new or repriced offer/)).not.toBeInTheDocument();
    });

    it('does not reload while the search shows an error', async () => {
      const { calls, changes, before } = await emptyList('', true);
      act(() => changes.emit('offer-change', change('CREATED', 'o-1', '199.00')));
      await pastReloadDelay();
      expect(searches(calls)).toBe(before);
    });

    it('drops a pending reload when the user searches again', async () => {
      const { calls, changes, user, before } = await emptyList();
      act(() => changes.emit('offer-change', change('CREATED', 'o-1', '199.00')));
      await user.click(screen.getByRole('button', { name: 'Filter stored offers' }));
      await pastReloadDelay();
      expect(searches(calls) - before).toBe(1);
    });

    it('drops a pending reload on unmount', async () => {
      const { calls, changes, view, before } = await emptyList();
      act(() => changes.emit('offer-change', change('CREATED', 'o-1', '199.00')));
      view.unmount();
      await pastReloadDelay();
      expect(searches(calls)).toBe(before);
    });
  });

  it('does not announce created offers that belong on pages not loaded yet', async () => {
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'GET /api/v1/flights/search': () => json(page(RESULTS, 'more')),
    });
    render(<App />);
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Origin'), 'MAD');
    await user.type(screen.getByLabelText('Destination'), 'JFK');
    await user.click(screen.getByRole('button', { name: 'Filter stored offers' }));
    await waitFor(() => expect(offerItem('o-1')).toBeInTheDocument());
    const changes = FakeEventSource.find('/flights/changes');

    act(() => changes.emit('offer-change', change('CREATED', 'o-8', '500.00'))); // beyond the last loaded price
    expect(screen.queryByText(/new or repriced offer/)).not.toBeInTheDocument();
    act(() => changes.emit('offer-change', change('CREATED', 'o-9', '300.00'))); // inside the loaded range
    expect(screen.getByText(/1 new or repriced offer for this route/)).toBeInTheDocument();
  });

  it('does not announce created offers above the max price, and drops malformed events', async () => {
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'GET /api/v1/flights/search': () => json(page(RESULTS)),
    });
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    render(<App />);
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Origin'), 'MAD');
    await user.type(screen.getByLabelText('Destination'), 'JFK');
    await user.type(screen.getByLabelText('Max price'), '400');
    await user.click(screen.getByRole('button', { name: 'Filter stored offers' }));
    await waitFor(() => expect(offerItem('o-1')).toBeInTheDocument());
    const changes = FakeEventSource.find('/flights/changes');

    act(() => changes.emit('offer-change', change('CREATED', 'o-8', '400.01')));
    act(() => changes.dispatchRaw('offer-change', '{not json'));
    expect(screen.queryByText(/new or repriced offer/)).not.toBeInTheDocument();
    act(() => changes.emit('offer-change', change('CREATED', 'o-9', '400.00')));
    expect(screen.getByText(/1 new or repriced offer for this route/)).toBeInTheDocument();
  });

  it('reopens a stream the server refused, after a delay, and re-queries', async () => {
    const changes = await loaded();
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      act(() => {
        changes.close(); // a non-200 answer: the browser gives up
        changes.fail();
      });
      expect(screen.getByText('Live updates unavailable')).toBeInTheDocument();
      const searches = vi.mocked(fetch).mock.calls.length;

      await act(() => vi.advanceTimersByTimeAsync(3000));
      const reopened = FakeEventSource.find('/flights/changes');
      expect(reopened).not.toBe(changes);
      act(() => reopened.open());
      expect(screen.getByText('Live')).toBeInTheDocument();
      await waitFor(() => expect(vi.mocked(fetch).mock.calls.length).toBeGreaterThan(searches));
    } finally {
      vi.useRealTimers();
    }
  });

  it('restores an offer that is created again after being removed', async () => {
    const changes = await loaded();
    act(() => changes.emit('offer-change', change('REMOVED', 'o-1', null)));
    act(() => changes.emit('offer-change', change('CREATED', 'o-1', '205.00')));

    expect(within(offerItem('o-1')).queryByText('No longer available')).not.toBeInTheDocument();
    expect(within(offerItem('o-1')).getByLabelText('Final price')).toHaveTextContent('205.00 EUR');
    expect(screen.queryByText(/new or repriced offer/)).not.toBeInTheDocument();
  });

  it('shows an error instead of failing when a response is not JSON', async () => {
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'GET /api/v1/flights/search': () => new Response('<html>fallback page</html>', { status: 200 }),
    });
    render(<App />);
    await userEvent.setup().click(screen.getByRole('button', { name: 'Filter stored offers' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('The server sent an unreadable response.');
  });

  it('withdraws the lowest-price claim when an unloaded offer drops into the loaded range', async () => {
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'GET /api/v1/flights/search': () => json(page(RESULTS, 'more')),
    });
    render(<App />);
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Origin'), 'MAD');
    await user.type(screen.getByLabelText('Destination'), 'JFK');
    await user.click(screen.getByRole('button', { name: 'Filter stored offers' }));
    await waitFor(() => expect(within(offerItem('o-1')).getByText('Lowest price')).toBeInTheDocument());

    act(() => FakeEventSource.find('/flights/changes').emit('offer-change', change('UPDATED', 'o-7', '150.00')));
    expect(screen.getByText(/1 new or repriced offer for this route/)).toBeInTheDocument();
    expect(screen.queryByText('Lowest price')).not.toBeInTheDocument();
  });

  it('re-queries after a reconnect, since missed changes are not replayed', async () => {
    const changes = await loaded();
    const before = vi.mocked(fetch).mock.calls.length;
    act(() => changes.fail());
    expect(screen.getByText('Reconnecting…')).toBeInTheDocument();
    act(() => changes.open());
    await waitFor(() => expect(vi.mocked(fetch).mock.calls.length).toBeGreaterThan(before));
  });
});

describe('StrictMode', () => {
  it('keeps exactly one live change stream open when effects run twice', async () => {
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'GET /api/v1/flights/search': () => json(page(RESULTS)),
    });
    render(
      <StrictMode>
        <App />
      </StrictMode>,
    );
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Origin'), 'MAD');
    await user.type(screen.getByLabelText('Destination'), 'JFK');
    await user.click(screen.getByRole('button', { name: 'Filter stored offers' }));
    await waitFor(() => expect(offerItem('o-1')).toBeInTheDocument());

    const open = FakeEventSource.instances.filter(
      (s) => s.url.includes('/flights/changes') && s.readyState !== FakeEventSource.CLOSED,
    );
    expect(open).toHaveLength(1);
  });
});

describe('supported airports and carriers', () => {
  it('checks the codes typed against the list the engine serves', async () => {
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'GET /api/v1/airports': () => json({ airports: ['JFK', 'MAD'] }),
    });
    render(<App />);
    const user = userEvent.setup();
    await waitFor(async () => {
      await user.clear(screen.getByLabelText('Origin'));
      await user.type(screen.getByLabelText('Origin'), 'XYZ');
      expect(screen.getByText('Invalid airport code')).toBeInTheDocument();
    });
    await user.clear(screen.getByLabelText('Origin'));
    await user.type(screen.getByLabelText('Origin'), 'MAD');
    expect(screen.queryByText('Invalid airport code')).not.toBeInTheDocument();
  });

  it('checks the carrier typed against the list the engine serves', async () => {
    installFetch({
      'GET /api/v1/providers/health': () => json(HEALTHY),
      'GET /api/v1/carriers': () => json({ carriers: ['IB', 'UX'] }),
    });
    render(<App />);
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Carrier'), 'ZZ');
    expect(await screen.findByText('Invalid carrier code')).toBeInTheDocument();
    await user.clear(screen.getByLabelText('Carrier'));
    await user.type(screen.getByLabelText('Carrier'), 'ib');
    expect(screen.queryByText('Invalid carrier code')).not.toBeInTheDocument();
  });

  it('falls back to format checks when the list cannot be read', async () => {
    installFetch({ 'GET /api/v1/providers/health': () => json(HEALTHY) }); // /airports answers 404
    render(<App />);
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Origin'), 'XYZ');
    expect(screen.queryByText('Invalid airport code')).not.toBeInTheDocument();
  });
});

describe('provider health', () => {
  it('shows each provider and flags an open circuit', async () => {
    installFetch({
      'GET /api/v1/providers/health': () =>
        json([HEALTHY[0], { ...HEALTHY[1]!, circuitState: 'OPEN', available: false, failureRate: 75 }]),
    });
    render(<App />);
    const panel = await screen.findByRole('region', { name: 'Provider health' });
    await waitFor(() => expect(within(panel).getByText('Unavailable (circuit OPEN)')).toBeInTheDocument());
    expect(within(panel).getByText(/failures 75%/)).toBeInTheDocument();
    expect(within(panel).getByText('Alpha')).toBeInTheDocument();
  });

  it('shows an error when health cannot be read and recovers on the next poll', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      let up = false;
      installFetch({
        'GET /api/v1/providers/health': () =>
          up ? json(HEALTHY) : problem(500, '/problems/internal-error', 'internal error'),
      });
      render(<App />);
      const panel = screen.getByRole('region', { name: 'Provider health' });
      expect(await within(panel).findByRole('alert')).toHaveTextContent('Health unavailable: internal error');

      up = true;
      await act(() => vi.advanceTimersByTimeAsync(10_000));
      await waitFor(() => expect(within(panel).getByText('Gamma')).toBeInTheDocument());
      expect(within(panel).queryByRole('alert')).not.toBeInTheDocument();
    } finally {
      vi.useRealTimers();
    }
  });
});
