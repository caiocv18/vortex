// Load on the two report endpoints, one scenario each, at a constant arrival rate.
//
// An open model on purpose: requests arrive at a fixed pace whether or not the previous ones
// answered, so a slow endpoint shows up as latency and as dropped iterations instead of quietly
// lowering the load, as a closed loop of virtual users would.
//
// Each report has its own pace. The profit report is a page someone opens now and then, and one
// request of it keeps a database connection for as long as it runs: at the pace of the other
// report it would only measure the queue for the five connections of the pool.
//
// The thresholds are the service level objective, not a description of today's numbers. While the
// reports run one query per product the run is expected to fail them (docs/performance/n-plus-one.md).
import http from 'k6/http';
import { check, fail } from 'k6';

const APP_URL = __ENV.APP_URL || 'http://localhost:8080';
const AUTH_URL = __ENV.AUTH_URL || 'http://localhost:8081';
// One request of the profit report every LUCRO_EVERY; TIPO_RATE requests per second of the other
const LUCRO_EVERY = __ENV.LUCRO_EVERY || '10s';
const TIPO_RATE = Number(__ENV.TIPO_RATE || 2);
const DURATION = __ENV.DURATION || '5m';
// Both reports run for this long before anything is measured: a JVM that has just started answers
// several times slower until the JIT compiler has seen the code, and that is not what the run compares
const WARMUP = __ENV.WARMUP || '60s';
const SUMMARY_FILE = __ENV.SUMMARY_FILE || '/results/summary.json';
// The seed of the perf profile gives every one of the 10 product types 200 products
const PRODUCT_TYPE_ID = Number(__ENV.PRODUCT_TYPE_ID || 1);

const SCENARIOS = {
  lucro_por_produto: '/api/relatorios/lucro-por-produto',
  produtos_por_tipo: `/api/relatorios/produtos-por-tipo?tipoProdutoId=${PRODUCT_TYPE_ID}`,
};

function scenario(report, rate, timeUnit, startTime, duration) {
  return {
    executor: 'constant-arrival-rate',
    rate,
    timeUnit,
    startTime,
    duration,
    preAllocatedVUs: 10,
    maxVUs: 50,
    env: { REPORT: report },
  };
}

export const options = {
  scenarios: {
    // The thresholds below select by scenario name, so the warm-up samples stay out of them
    warmup_lucro: scenario('lucro_por_produto', 1, LUCRO_EVERY, '0s', WARMUP),
    warmup_tipo: scenario('produtos_por_tipo', TIPO_RATE, '1s', '0s', WARMUP),
    lucro_por_produto: scenario('lucro_por_produto', 1, LUCRO_EVERY, WARMUP, DURATION),
    produtos_por_tipo: scenario('produtos_por_tipo', TIPO_RATE, '1s', WARMUP, DURATION),
  },
  thresholds: {
    'http_req_duration{scenario:lucro_por_produto}': ['p(95)<500'],
    'http_req_duration{scenario:produtos_por_tipo}': ['p(95)<500'],
    'http_req_failed{scenario:lucro_por_produto}': ['rate<0.01'],
    'http_req_failed{scenario:produtos_por_tipo}': ['rate<0.01'],
    'dropped_iterations{scenario:lucro_por_produto}': ['count<1'],
    'dropped_iterations{scenario:produtos_por_tipo}': ['count<1'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
  // The reports answer a few hundred kilobytes each; nothing reads the body past the status
  discardResponseBodies: true,
};

// One login for the whole run: the access token lasts 15 minutes, and five wrong passwords in
// 15 minutes lock the user for 30, so a bad credential stops here instead of in every iteration.
export function setup() {
  const response = http.post(
    `${AUTH_URL}/api/auth/login`,
    JSON.stringify({ identifier: __ENV.K6_USER, password: __ENV.K6_PASSWORD }),
    { headers: { 'Content-Type': 'application/json' }, responseType: 'text', tags: { phase: 'setup' } },
  );
  if (response.status !== 200) {
    fail(`login answered ${response.status}; is the load user registered (./load/perf.sh register)?`);
  }
  const token = response.json('data.accessToken');
  if (!token) {
    fail('login answered 200 without data.accessToken');
  }
  return { token };
}

export default function (data) {
  const response = http.get(`${APP_URL}${SCENARIOS[__ENV.REPORT]}`, {
    headers: { Authorization: `Bearer ${data.token}` },
    timeout: '120s',
  });
  check(response, { 'status is 200': (r) => r.status === 200 });
}

function line(data, metric, label) {
  const values = (data.metrics[metric] || {}).values;
  if (!values) {
    return `${label}: no samples\n`;
  }
  const ms = (name) => `${name}=${values[name].toFixed(0)}ms`;
  return `${label}: ${['med', 'p(95)', 'p(99)', 'max'].map(ms).join(' ')}\n`;
}

export function handleSummary(data) {
  // The summary carries what setup() returned, and that is the access token: it never reaches a file
  delete data.setup_data;
  const text =
    line(data, 'http_req_duration{scenario:lucro_por_produto}', 'lucro-por-produto') +
    line(data, 'http_req_duration{scenario:produtos_por_tipo}', 'produtos-por-tipo') +
    `summary written to ${SUMMARY_FILE}\n`;
  return {
    stdout: text,
    [SUMMARY_FILE]: JSON.stringify(data, null, 2),
  };
}
