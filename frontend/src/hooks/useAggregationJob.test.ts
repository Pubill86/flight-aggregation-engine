import { act, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useAggregationJob } from './useAggregationJob';
import { FakeEventSource, installEventSource, installFetch, job, json, problem } from '../test/fakes';

beforeEach(() => installEventSource());
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('useAggregationJob', () => {
  it('ignores a late poll answer for an earlier job and keeps following the current one', async () => {
    let answerFirstPoll: (r: Response) => void = () => {};
    let started = 0;
    installFetch({
      'POST /api/v1/aggregation/search': () => json(job('PENDING', { jobId: ++started === 1 ? 'job-a' : 'job-b' }), 202),
      'GET /api/v1/aggregation/job-a': () => new Promise<Response>((resolve) => (answerFirstPoll = resolve)),
    });
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const { result } = renderHook(() => useAggregationJob());

    await act(() => result.current.start('MAD', 'JFK', '2027-01-15'));
    act(() => FakeEventSource.find('job-a/events').fail());          // job A falls back to polling
    await act(() => vi.advanceTimersByTimeAsync(2000));                // its poll is now in flight

    await act(() => result.current.start('MAD', 'BCN', '2027-01-15')); // the user starts job B
    const streamB = FakeEventSource.find('job-b/events');
    await act(async () => answerFirstPoll(json(job('COMPLETED', { jobId: 'job-a' }))));

    expect(result.current.job?.jobId).toBe('job-b');
    expect(streamB.readyState).not.toBe(FakeEventSource.CLOSED);
    act(() => streamB.emit('job', job('RUNNING', { jobId: 'job-b' })));
    expect(result.current.job?.status).toBe('RUNNING');
  });

  it('polls one request at a time and stops on a client error', async () => {
    let polls = 0;
    installFetch({
      'POST /api/v1/aggregation/search': () => json(job('PENDING'), 202),
      'GET /api/v1/aggregation/job-1': () => {
        polls++;
        return polls === 1 ? json(job('RUNNING')) : problem(404, '/problems/not-found', 'no job');
      },
    });
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const { result } = renderHook(() => useAggregationJob());
    await act(() => result.current.start('MAD', 'JFK', '2027-01-15'));
    act(() => FakeEventSource.find('/events').fail());

    await act(() => vi.advanceTimersByTimeAsync(2000));
    await waitFor(() => expect(result.current.job?.status).toBe('RUNNING'));
    await act(() => vi.advanceTimersByTimeAsync(2000));
    await waitFor(() => expect(result.current.error?.status).toBe(404));
    await act(() => vi.advanceTimersByTimeAsync(10_000));
    expect(polls).toBe(2);
  });

  it('does not follow a job whose start answers after unmount', async () => {
    let answer: (r: Response) => void = () => {};
    installFetch({ 'POST /api/v1/aggregation/search': () => new Promise<Response>((resolve) => (answer = resolve)) });
    const { result, unmount } = renderHook(() => useAggregationJob());
    const starting = result.current.start('MAD', 'JFK', '2027-01-15');
    unmount();
    answer(json(job('PENDING'), 202));
    await starting;
    expect(FakeEventSource.instances).toHaveLength(0);
  });
});
