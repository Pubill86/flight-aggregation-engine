import type { Leg, Money } from './api/types';

export const money = (m: Money): string => `${m.amount} ${m.currency}`;

/**
 * Compares two non-negative decimal strings exactly, without converting to floating point.
 * @returns a negative number, zero or a positive number
 */
export function compareDecimal(a: string, b: string): number {
  const [ai = '0', af = ''] = a.split('.');
  const [bi = '0', bf = ''] = b.split('.');
  const intA = ai.replace(/^0+(?=\d)/, '');
  const intB = bi.replace(/^0+(?=\d)/, '');
  if (intA.length !== intB.length) return intA.length - intB.length;
  if (intA !== intB) return intA < intB ? -1 : 1;
  const width = Math.max(af.length, bf.length);
  const fracA = af.padEnd(width, '0');
  const fracB = bf.padEnd(width, '0');
  return fracA === fracB ? 0 : fracA < fracB ? -1 : 1;
}

/** Local time at the airport, as the provider sent it (ISO-8601 with offset). */
export const localTime = (iso: string): string => iso.slice(11, 16);

export function duration(legs: Leg[]): string {
  const first = legs[0];
  const last = legs[legs.length - 1];
  if (!first || !last) return '';
  const minutes = Math.round((Date.parse(last.arrival) - Date.parse(first.departure)) / 60_000);
  return `${Math.floor(minutes / 60)}h ${String(minutes % 60).padStart(2, '0')}m`;
}

export const stops = (legs: Leg[]): string =>
  legs.length <= 1 ? 'Direct' : `${legs.length - 1} stop${legs.length > 2 ? 's' : ''}`;
