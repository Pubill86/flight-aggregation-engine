import { useEffect, useState } from 'react';
import { api } from '../api/client';

/**
 * A code list of the engine, read once. `null` while loading or when the list cannot be read: the form then checks
 * formats only, and the engine still rejects an unsupported code.
 */
function useSupportedCodes(load: () => Promise<readonly string[]>): readonly string[] | null {
  const [codes, setCodes] = useState<readonly string[] | null>(null);

  useEffect(() => {
    let current = true;
    load().then(
      (result) => {
        if (current) setCodes(result);
      },
      () => {},
    );
    return () => {
      current = false;
    };
  }, [load]);

  return codes;
}

const loadAirports = () => api.airports().then((r) => r.airports);
const loadCarriers = () => api.carriers().then((r) => r.carriers);

/** The airport codes the engine accepts as origin or destination (`GET /api/v1/airports`). */
export const useAirports = () => useSupportedCodes(loadAirports);

/** The carrier codes the engine accepts as the search filter (`GET /api/v1/carriers`). */
export const useCarriers = () => useSupportedCodes(loadCarriers);
