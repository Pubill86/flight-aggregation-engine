import { useCallback, useEffect, useRef, useState } from 'react';
import { api, ApiError, toApiError } from '../api/client';
import { eventData } from '../api/events';
import { FINAL_STATUSES, type Job, type JobStatus } from '../api/types';

const RANK: Record<JobStatus, number> = { PENDING: 0, RUNNING: 1, COMPLETED: 2, PARTIAL: 2, FAILED: 2 };
const POLL_MS = 2000;

export const isFinal = (job: Job | null): boolean => job !== null && FINAL_STATUSES.includes(job.status);

export interface AggregationState {
  job: Job | null;
  error: ApiError | null;
  starting: boolean;
}

/**
 * Starts an aggregation job and follows it over SSE until a final status (ADR-0008, job stream). If the stream
 * fails, the hook polls the job instead, one request at a time, and stops on a client error. Only the job most
 * recently started is followed: answers for an earlier job are ignored, and older states never replace newer ones.
 */
export function useAggregationJob() {
  const [state, setState] = useState<AggregationState>({ job: null, error: null, starting: false });
  /** Incremented on every start and on unmount; a follow-up whose generation is stale does nothing. */
  const generation = useRef(0);
  const stopFollowing = useRef<() => void>(() => {});

  const follow = useCallback((jobId: string, current: number) => {
    let stopped = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const source = new EventSource(api.jobEventsUrl(jobId));
    const live = () => !stopped && generation.current === current;
    const stop = () => {
      stopped = true;
      source.close();
      clearTimeout(timer);
    };
    stopFollowing.current = stop;

    const accept = (next: Job) => {
      if (!live() || next.jobId !== jobId) return;
      setState((s) => {
        const prev = s.job;
        if (prev && prev.jobId === next.jobId && RANK[next.status] < RANK[prev.status]) return s;
        return { ...s, job: next };
      });
      if (FINAL_STATUSES.includes(next.status)) stop();
    };

    // Chained timeouts: the next request starts only after the previous one answered.
    const poll = () => {
      timer = setTimeout(() => {
        api.job(jobId).then(
          (job) => {
            accept(job);
            if (live()) poll();
          },
          (e: unknown) => {
            const error = toApiError(e);
            if (error.status >= 400 && error.status < 500) {
              if (live()) setState((s) => ({ ...s, error }));
              stop();
            } else if (live()) {
              poll(); // server or network error: keep trying
            }
          },
        );
      }, POLL_MS);
    };

    source.addEventListener('job', (event) => {
      const job = eventData<Job>(event);
      if (job) accept(job);
    });
    // The server completes the stream after the final state; any other error means the stream is unreliable.
    source.onerror = () => {
      source.close();
      if (live() && timer === undefined) poll();
    };
  }, []);

  const start = useCallback(
    async (origin: string, destination: string, departureDate: string) => {
      stopFollowing.current();
      const current = ++generation.current;
      setState({ job: null, error: null, starting: true });
      try {
        const job = await api.startAggregation(origin, destination, departureDate);
        if (current !== generation.current) return; // a newer search started, or the hook unmounted
        setState({ job, error: null, starting: false });
        if (!FINAL_STATUSES.includes(job.status)) follow(job.jobId, current);
      } catch (e) {
        if (current !== generation.current) return;
        setState({ job: null, error: toApiError(e), starting: false });
      }
    },
    [follow],
  );

  useEffect(
    () => () => {
      generation.current++;
      stopFollowing.current();
    },
    [],
  );

  return { ...state, start };
}
