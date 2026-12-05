import { afterEach, describe, expect, it, vi } from 'vitest';
import { api, ApiError, searchQuery } from './client';
import { EMPTY_FILTERS } from '../components/SearchForm';
import { installFetch, json, page, problem } from '../test/fakes';

afterEach(() => vi.unstubAllGlobals());

describe('searchQuery', () => {
  it('leaves out empty filters and normalizes codes', () => {
    const query = new URLSearchParams(searchQuery({ ...EMPTY_FILTERS, origin: 'mad', carrier: ' ib ' }, 20));
    expect(Object.fromEntries(query)).toEqual({ origin: 'MAD', carrier: 'IB', sort: 'PRICE_ASC', pageSize: '20' });
  });

  it('passes the cursor back unchanged', () => {
    const cursor = 'djF8UFJJQ0VfQVND.c2ln+/=';
    expect(new URLSearchParams(searchQuery(EMPTY_FILTERS, 20, cursor)).get('cursor')).toBe(cursor);
  });
});

describe('api', () => {
  it('returns the parsed body on success', async () => {
    installFetch({ 'GET /api/v1/flights/search': () => json(page([])) });
    await expect(api.search(EMPTY_FILTERS, 20)).resolves.toMatchObject({ items: [], hasNext: false });
  });

  it('turns a problem detail into an ApiError with its fields', async () => {
    installFetch({
      'GET /api/v1/flights/search': () =>
        problem(400, '/problems/invalid-request', 'invalid search', { errors: { origin: 'not an airport code' } }),
    });
    const error = (await api.search(EMPTY_FILTERS, 20).catch((e: unknown) => e)) as ApiError;
    expect(error).toBeInstanceOf(ApiError);
    expect(error.status).toBe(400);
    expect(error.message).toBe('invalid search');
    expect(error.problem.errors).toEqual({ origin: 'not an airport code' });
    expect(error.invalidCursor).toBe(false);
  });

  it('recognizes an invalid cursor', async () => {
    installFetch({ 'GET /api/v1/flights/search': () => problem(400, '/problems/invalid-cursor', 'restart') });
    const error = (await api.search(EMPTY_FILTERS, 20, 'x').catch((e: unknown) => e)) as ApiError;
    expect(error.invalidCursor).toBe(true);
  });

  it('reports a network failure as status 0', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('Failed to fetch')));
    await expect(api.providerHealth()).rejects.toMatchObject({ status: 0, message: 'The server could not be reached.' });
  });

  it('keeps the status line when the error body is not JSON', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('gateway down', { status: 502, statusText: 'Bad Gateway' })));
    await expect(api.providerHealth()).rejects.toMatchObject({ status: 502, message: 'Bad Gateway' });
  });
});
