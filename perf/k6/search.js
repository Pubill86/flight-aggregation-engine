// Search load against a seeded read model (perf/README.md): concurrent cold searches, cache hits and deep keyset
// pagination. Run with BASE_URL pointing at the engine; seed the read model first (perf/seed/seed-offers.sql).
import http from 'k6/http';
import { check } from 'k6';
import { Trend } from 'k6/metrics';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const DEEP_PAGES = Number(__ENV.DEEP_PAGES || 100);
const AIRPORTS = ['MAD', 'BCN', 'JFK', 'LHR', 'CDG', 'FCO', 'AMS', 'FRA', 'LIS', 'MUC',
  'ZRH', 'DUB', 'ATH', 'VIE', 'CPH', 'OSL', 'ARN', 'BRU', 'MIA', 'BOS'];
const CARRIERS = ['IB', 'VY', 'BA', 'AF', 'KL', 'LH', 'TP', 'AZ', 'UX', 'DL'];

const deepPage = new Trend('deep_page_duration', true);
const lastPages = new Trend('deep_last_pages_duration', true);

export const options = {
  scenarios: {
    cold_search: {
      executor: 'constant-arrival-rate', exec: 'coldSearch', rate: Number(__ENV.COLD_RATE || 40), timeUnit: '1s',
      duration: __ENV.DURATION || '60s', preAllocatedVUs: 50, maxVUs: 200,
    },
    cached_search: {
      executor: 'constant-arrival-rate', exec: 'cachedSearch', rate: Number(__ENV.CACHED_RATE || 120), timeUnit: '1s',
      duration: __ENV.DURATION || '60s', preAllocatedVUs: 50, maxVUs: 200,
    },
    deep_pagination: {
      executor: 'per-vu-iterations', exec: 'deepPagination', vus: 2, iterations: 1, maxDuration: '5m',
    },
  },
  thresholds: {
    'http_req_failed': ['rate<0.01'],
    'http_req_duration{scenario:cold_search}': ['p(95)<300'],
    'http_req_duration{scenario:cached_search}': ['p(95)<50'],
    'deep_page_duration': ['p(95)<300'],
    // keyset: the last pages cost about the same as the first ones
    'deep_last_pages_duration': ['p(95)<300'],
  },
};

const pick = (list) => list[Math.floor(Math.random() * list.length)];
const date = () => `2027-01-${String(1 + Math.floor(Math.random() * 28)).padStart(2, '0')}`;

/** Random route, date and filters: mostly cache misses. */
export function coldSearch() {
  const origin = pick(AIRPORTS);
  let destination = pick(AIRPORTS);
  while (destination === origin) destination = pick(AIRPORTS);
  let url = `${BASE}/api/v1/flights/search?origin=${origin}&destination=${destination}&departureDate=${date()}`;
  if (Math.random() < 0.5) url += `&maxPrice=${100 + Math.floor(Math.random() * 1900)}`;
  if (Math.random() < 0.3) url += `&carrier=${pick(CARRIERS)}`;
  if (Math.random() < 0.3) url += '&sort=PRICE_DESC';
  const res = http.get(url, { tags: { name: 'search' } });
  check(res, { 'search 200': (r) => r.status === 200 });
}

/** The same few popular searches: served from Redis after the first request. */
export function cachedSearch() {
  const routes = ['origin=MAD&destination=JFK&departureDate=2027-01-15', 'origin=MAD&destination=BCN&departureDate=2027-01-10',
    'origin=LHR&destination=CDG&departureDate=2027-01-20'];
  const res = http.get(`${BASE}/api/v1/flights/search?${pick(routes)}&pageSize=20`, { tags: { name: 'search' } });
  check(res, { 'search 200': (r) => r.status === 200 });
}

/** Follows nextCursor through the hot route, 100 offers per page. */
export function deepPagination() {
  const route = `${BASE}/api/v1/flights/search?origin=MAD&destination=JFK&departureDate=2027-01-15&pageSize=100`
    + `&sort=${__VU % 2 === 0 ? 'PRICE_DESC' : 'PRICE_ASC'}`;
  let cursor = null;
  for (let page = 1; page <= DEEP_PAGES; page++) {
    const res = http.get(cursor ? `${route}&cursor=${encodeURIComponent(cursor)}` : route, { tags: { name: 'search page' } });
    if (!check(res, { 'page 200': (r) => r.status === 200 })) return;
    deepPage.add(res.timings.duration);
    if (page > DEEP_PAGES - 10) lastPages.add(res.timings.duration);
    cursor = res.json('nextCursor');
    if (!cursor) return;
  }
}
