// Scripted browser smoke test of the dashboard against the composed stack (Phase 5 entry criterion 3):
// a COMPLETED search with offers, then a PARTIAL one with the partial-results banner while mock-gamma fails.
// Run with the grafana/k6:*-with-browser image; DASHBOARD_URL is the nginx front end (one origin with /api).
import { browser } from 'k6/browser';
import http from 'k6/http';
import { check } from 'k6';

const DASHBOARD = __ENV.DASHBOARD_URL || 'http://localhost:3000';
const MOCKS = {
  alpha: __ENV.MOCK_ALPHA_URL || 'http://localhost:8091',
  beta: __ENV.MOCK_BETA_URL || 'http://localhost:8092',
  gamma: __ENV.MOCK_GAMMA_URL || 'http://localhost:8093',
};
const HEALTHY = { errorRate: 0, latencyMinMs: 100, latencyMaxMs: 300 };
const BROKEN = { errorRate: 1, latencyMinMs: 0, latencyMaxMs: 10 };
const DEFAULTS = { errorRate: 0.1, latencyMinMs: 100, latencyMaxMs: 5000 };

export const options = {
  scenarios: {
    ui: { executor: 'shared-iterations', iterations: 1, vus: 1, options: { browser: { type: 'chromium' } } },
  },
  thresholds: { checks: ['rate==1.0'] },
};

function faults(mock, body) {
  const res = http.put(`${mock}/admin/faults`, JSON.stringify(body), { headers: { 'Content-Type': 'application/json' } });
  check(res, { [`faults set on ${mock}`]: (r) => r.status === 200 });
}

/** Sets controlled React inputs the way typing does: the native value setter, then a bubbling input event. */
async function search(page, origin, destination, date) {
  await page.evaluate(([values]) => {
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
    for (const [id, value] of Object.entries(values)) {
      const input = document.getElementById(id);
      setter.call(input, value);
      input.dispatchEvent(new Event('input', { bubbles: true }));
    }
  }, [{ origin, destination, departureDate: date }]);
  await page.locator('button[type="submit"]').click();
}

async function finalStatus(page) {
  await page.waitForFunction(() => {
    const status = document.querySelector('#job-title .status');
    return status && ['COMPLETED', 'PARTIAL', 'FAILED'].includes(status.textContent);
  }, { timeout: 20000, polling: 200 });
  return page.evaluate(() => document.querySelector('#job-title .status').textContent);
}

export default async function () {
  Object.values(MOCKS).forEach((mock) => faults(mock, HEALTHY));
  const page = await browser.newPage();
  try {
    await page.goto(DASHBOARD, { waitUntil: 'networkidle' });

    // 1. COMPLETED: every provider answers; offers are listed with a final price.
    await search(page, 'MAD', 'JFK', '2027-01-15');
    check(await finalStatus(page), { 'job COMPLETED': (s) => s === 'COMPLETED' });
    await page.waitForFunction(() => document.querySelectorAll('li.offer').length > 0, { timeout: 15000, polling: 200 });
    const firstPrice = await page.evaluate(() => document.querySelector('li.offer .final')?.textContent ?? '');
    check(firstPrice, { 'offer shows a final price': (t) => /\d/.test(t) });
    check(await page.evaluate(() => document.querySelectorAll('li.offer.lowest').length),
      { 'cheapest offer marked': (n) => n === 1 });

    // 2. PARTIAL: Gamma fails every attempt; the banner names it and offers from Alpha and Beta are shown.
    faults(MOCKS.gamma, BROKEN);
    await search(page, 'MAD', 'BCN', '2027-01-16');
    check(await finalStatus(page), { 'job PARTIAL': (s) => s === 'PARTIAL' });
    const banner = await page.evaluate(() => document.querySelector('.job .banner.warning')?.textContent ?? '');
    check(banner, { 'partial-results banner names Gamma': (t) => t.includes('Partial results') && /gamma/i.test(t) });
    await page.waitForFunction(() => document.querySelectorAll('li.offer').length > 0, { timeout: 15000, polling: 200 });
    check(true, { 'offers shown despite the failed provider': (v) => v });
  } finally {
    await page.close();
    Object.values(MOCKS).forEach((mock) => faults(mock, DEFAULTS));
  }
}
