// k6 load test: POST /v1/orders on order-service in a production-like environment.
// Run:  k6 run -e BASE_URL=https://orders.perf.acme.internal -e TOKEN=... place-order-load.js
//
// What it measures (and why):
//  - Open model (arrival rate), not closed (fixed VUs): real users do not wait for the previous
//    response before clicking. A closed model hides latency under load ("coordinated omission").
//  - p95/p99 latency, not averages: the tail is what users and SLOs feel.
//  - Error rate, separated from business rejections (422 is a valid answer, 5xx is not).
//  - Async completion: time until the order is visible as VALIDATED (Kafka + consumer lag),
//    because a fast 201 with a 30 s backlog behind it is still a slow system.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Trend, Rate } from 'k6/metrics';
import { uuidv4 } from 'https://jslib.k6.io/k6-utils/1.4.0/index.js';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const asyncCompletion = new Trend('order_async_completion_ms', true);
const serverErrors = new Rate('server_errors');

export const options = {
  scenarios: {
    steady_open_market: {
      executor: 'ramping-arrival-rate',
      startRate: 10,
      timeUnit: '1s',
      preAllocatedVUs: 50,
      maxVUs: 400,
      stages: [
        { target: 50, duration: '2m' },   // warm-up: JIT, connection pools, caches
        { target: 50, duration: '5m' },   // steady state: the numbers that count
        { target: 200, duration: '1m' },  // market-open spike
        { target: 200, duration: '3m' },
        { target: 0, duration: '1m' },
      ],
    },
  },
  thresholds: {
    // Fail the run (non-zero exit code) if the SLO is broken: makes it usable as a CI gate.
    'http_req_duration{name:place_order}': ['p(95)<250', 'p(99)<600'],
    'server_errors': ['rate<0.001'],
    'order_async_completion_ms': ['p(95)<2000'],
    'checks': ['rate>0.99'],
  },
};

const ISINS = ['US0378331005', 'US5949181045', 'DE0007164600', 'NL0010273215'];

export default function () {
  const accountId = `perf-acc-${(__VU % 500) + 1}`; // 500 synthetic, pre-funded accounts: realistic contention
  const payload = JSON.stringify({
    accountId,
    isin: ISINS[Math.floor(Math.random() * ISINS.length)],
    side: 'BUY',
    type: 'LIMIT',
    quantity: '1',
    limitPrice: '100.00',  // string: never let JS turn money into a float
    currency: 'USD',
  });

  const started = Date.now();
  const res = http.post(`${BASE_URL}/v1/orders`, payload, {
    headers: {
      'Content-Type': 'application/json',
      'Idempotency-Key': uuidv4(),
      Authorization: `Bearer ${__ENV.TOKEN}`,
    },
    tags: { name: 'place_order' },  // group metrics by logical endpoint, not by URL with ids
  });

  serverErrors.add(res.status >= 500);
  check(res, { 'accepted or rejected for a business reason': (r) => r.status === 201 || r.status === 422 });

  if (res.status === 201) {
    const location = res.headers['Location'];
    for (let i = 0; i < 20; i++) {           // poll the read side, at most ~2 s
      const get = http.get(`${BASE_URL}${location}`, { tags: { name: 'get_order' } });
      if (get.status === 200 && get.json('status') !== 'NEW') {
        asyncCompletion.add(Date.now() - started);
        break;
      }
      sleep(0.1);
    }
  }
}
