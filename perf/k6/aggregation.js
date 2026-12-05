// Aggregation jobs while providers fail (perf/README.md): every mock answers HTTP 500 to 30 % of the attempts and
// takes 100-2000 ms. Jobs must still finish within the fan-out deadline, mostly COMPLETED or PARTIAL, never stuck.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const MOCKS = (__ENV.MOCK_URLS || 'http://localhost:8091,http://localhost:8092,http://localhost:8093').split(',');
const FAULTS = { errorRate: Number(__ENV.ERROR_RATE || 0.3), latencyMinMs: 100, latencyMaxMs: 2000 };
const DEFAULTS = { errorRate: 0.1, latencyMinMs: 100, latencyMaxMs: 5000 };
const JSON_HEADERS = { headers: { 'Content-Type': 'application/json' } };

const jobDuration = new Trend('job_duration', true);
const jobFailed = new Rate('job_failed');
const jobPartial = new Rate('job_partial');
const jobStuck = new Counter('job_stuck');
const rejected = new Counter('job_rejected_capacity');

export const options = {
  scenarios: {
    jobs: {
      executor: 'constant-arrival-rate', rate: Number(__ENV.JOB_RATE || 2), timeUnit: '1s',
      duration: __ENV.DURATION || '60s', preAllocatedVUs: 40, maxVUs: 120,
    },
  },
  thresholds: {
    job_duration: ['p(95)<13000'],   // the 12 s fan-out deadline plus publishing
    job_failed: ['rate<0.05'],        // FAILED only when all three providers fail
    job_stuck: ['count==0'],
    job_rejected_capacity: ['count==0'],
  },
};

function setFaults(faults) {
  for (const mock of MOCKS) {
    const res = http.put(`${mock}/admin/faults`, JSON.stringify(faults), JSON_HEADERS);
    check(res, { 'faults set': (r) => r.status === 200 });
  }
}

export function setup() {
  setFaults(FAULTS);
}

export function teardown() {
  setFaults(DEFAULTS);
}

const AIRPORTS = ['MAD', 'BCN', 'JFK', 'LHR', 'CDG', 'FCO', 'AMS', 'FRA'];

export default function () {
  const origin = AIRPORTS[Math.floor(Math.random() * AIRPORTS.length)];
  const destination = AIRPORTS.filter((a) => a !== origin)[Math.floor(Math.random() * (AIRPORTS.length - 1))];
  const day = String(1 + Math.floor(Math.random() * 28)).padStart(2, '0');
  const started = Date.now();
  const res = http.post(`${BASE}/api/v1/aggregation/search`,
    JSON.stringify({ origin, destination, departureDate: `2027-02-${day}` }), { ...JSON_HEADERS, tags: { name: 'start job' } });
  if (res.status === 503) {
    rejected.add(1);
    return;
  }
  if (!check(res, { 'job accepted': (r) => r.status === 202 })) return;
  const location = res.headers.Location;
  for (let i = 0; i < 30; i++) {
    sleep(0.5);
    const job = http.get(`${BASE}${location}`, { tags: { name: 'job status' } }).json();
    if (['COMPLETED', 'PARTIAL', 'FAILED'].includes(job.status)) {
      jobDuration.add(Date.now() - started);
      jobFailed.add(job.status === 'FAILED');
      jobPartial.add(job.status === 'PARTIAL');
      return;
    }
  }
  jobStuck.add(1);
}
