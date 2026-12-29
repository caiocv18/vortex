// What the scripts of this folder share: the pace of a scenario, the login, the request and the summary.
import http from 'k6/http';
import { check, fail } from 'k6';

const APP_URL = __ENV.APP_URL || 'http://localhost:8080';
const AUTH_URL = __ENV.AUTH_URL || 'http://localhost:8081';
const SUMMARY_FILE = __ENV.SUMMARY_FILE || '/results/summary.json';

export const DURATION = __ENV.DURATION || '5m';
// Every scenario runs for this long before anything is measured: a JVM that has just started answers
// several times slower until the JIT compiler has seen the code, and that is not what the run compares
export const WARMUP = __ENV.WARMUP || '60s';

// An open model on purpose: requests arrive at a fixed pace whether or not the previous ones
// answered, so a slow endpoint shows up as latency and as dropped iterations instead of quietly
// lowering the load, as a closed loop of virtual users would.
export function scenario(rate, timeUnit, startTime, duration, env) {
  return {
    executor: 'constant-arrival-rate',
    rate,
    timeUnit,
    startTime,
    duration,
    preAllocatedVUs: 10,
    maxVUs: 50,
    env,
  };
}

// One login for the whole run: the access token lasts 15 minutes, and five wrong passwords in
// 15 minutes lock the user for 30, so a bad credential stops here instead of in every iteration.
export function login() {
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

export function get(path, token, params = {}) {
  const response = http.get(`${APP_URL}${path}`, {
    headers: { Authorization: `Bearer ${token}` },
    timeout: '120s',
    ...params,
  });
  check(response, { 'status is 200': (r) => r.status === 200 });
  return response;
}

function line(data, scenarioName, label) {
  const values = data.metrics[`http_req_duration{scenario:${scenarioName}}`]?.values;
  if (!values) {
    return `${label}: no samples\n`;
  }
  const ms = (name) => `${name}=${values[name].toFixed(0)}ms`;
  return `${label}: ${['med', 'p(95)', 'p(99)', 'max'].map(ms).join(' ')}\n`;
}

// labels: scenario name to the name shown in the terminal
export function summarize(data, labels) {
  // The summary carries what setup() returned, and that is the access token: it never reaches a file
  delete data.setup_data;
  const lines = Object.entries(labels).map(([name, label]) => line(data, name, label));
  return {
    stdout: `${lines.join('')}summary written to ${SUMMARY_FILE}\n`,
    [SUMMARY_FILE]: JSON.stringify(data, null, 2),
  };
}
