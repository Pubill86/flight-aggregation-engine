import { useCallback, useEffect, useState } from 'react';
import { api, ApiError, toApiError } from '../api/client';
import type { ProviderHealth } from '../api/types';

/** Polls the circuit-breaker state of every provider; the values are those of the instance that answered. */
export function useProviderHealth(intervalMs = 10_000) {
  const [providers, setProviders] = useState<ProviderHealth[] | null>(null);
  const [error, setError] = useState<ApiError | null>(null);

  const load = useCallback(() => {
    api.providerHealth().then(
      (result) => {
        setProviders(result);
        setError(null);
      },
      (e: unknown) => setError(toApiError(e)),
    );
  }, []);

  useEffect(() => {
    load();
    const timer = setInterval(load, intervalMs);
    return () => clearInterval(timer);
  }, [load, intervalMs]);

  return { providers, error, reload: load };
}
