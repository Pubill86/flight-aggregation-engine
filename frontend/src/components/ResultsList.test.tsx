import { describe, expect, it } from 'vitest';
import { lowestPriceId } from './ResultsList';
import { offer } from '../test/fakes';

const items = [offer('a', '300.00'), offer('b', '120.00'), offer('c', '150.00')];

describe('lowestPriceId', () => {
  it('marks the lowest loaded price when sorted lowest first, even with pages left', () => {
    expect(lowestPriceId(items, 'PRICE_ASC', true)).toBe('b');
  });

  it('marks nothing when sorted highest first with pages left: the lowest price is not loaded yet', () => {
    expect(lowestPriceId(items, 'PRICE_DESC', true)).toBeNull();
    expect(lowestPriceId(items, 'PRICE_DESC', false)).toBe('b');
  });

  it('marks nothing when prices are in different currencies', () => {
    const mixed = [...items, offer('d', '50.00', { finalPrice: { amount: '50.00', currency: 'USD' } })];
    expect(lowestPriceId(mixed, 'PRICE_ASC', false)).toBeNull();
  });

  it('ignores removed offers', () => {
    expect(lowestPriceId([{ ...items[1]!, removed: true }, items[2]!], 'PRICE_ASC', false)).toBe('c');
  });
});
