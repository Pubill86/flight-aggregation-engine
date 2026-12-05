import { describe, expect, it } from 'vitest';
import { compareDecimal, duration, localTime, stops } from './format';
import { offer } from './test/fakes';

describe('compareDecimal', () => {
  it('compares exactly, whatever the scale', () => {
    expect(compareDecimal('99.99', '100.00')).toBeLessThan(0);
    expect(compareDecimal('100.1', '100.10')).toBe(0);
    expect(compareDecimal('100.10', '100.09')).toBeGreaterThan(0);
    expect(compareDecimal('0100', '100')).toBe(0);
  });

  it('is not fooled by digits a double would lose', () => {
    expect(compareDecimal('9007199254740993.01', '9007199254740993.02')).toBeLessThan(0);
  });
});

describe('itinerary formatting', () => {
  const legs = offer('a', '1.00').legs;

  it('shows local times as the provider sent them', () => {
    expect(localTime(legs[0]!.departure)).toBe('10:30');
    expect(localTime(legs[0]!.arrival)).toBe('13:05');
  });

  it('computes the elapsed time across time zones', () => {
    expect(duration(legs)).toBe('8h 35m');
  });

  it('names the number of stops', () => {
    expect(stops(legs)).toBe('Direct');
    expect(stops([...legs, ...legs])).toBe('1 stop');
    expect(stops([...legs, ...legs, ...legs])).toBe('2 stops');
  });
});
