// Load on the paged movement list, first page, one scenario per page size, at a constant arrival rate.
//
// 20 rows is the size the API uses when the client asks for none, and 100 the largest it serves: a size
// above that is cut to 100. Both cost the same statements (docs/performance/n-plus-one.md), so what
// separates the two scenarios is the rows that are read, mapped and written as JSON.
//
// The thresholds are the service level objective of the reports, applied to each size.
import { fail } from 'k6';
import { DURATION, WARMUP, get, login, scenario, summarize } from './common.js';

// Requests per second of each page size
const MOVIMENTOS_RATE = Number(__ENV.MOVIMENTOS_RATE || 2);

const SIZES = { movimentos_20: 20, movimentos_100: 100 };

const page = (size) => `/api/movimentos?page=0&size=${size}`;
const pace = (size, startTime, duration) => scenario(MOVIMENTOS_RATE, '1s', startTime, duration, { SIZE: `${size}` });

export const options = {
  scenarios: {
    // The thresholds below select by scenario name, so the warm-up samples stay out of them
    warmup_20: pace(SIZES.movimentos_20, '0s', WARMUP),
    warmup_100: pace(SIZES.movimentos_100, '0s', WARMUP),
    movimentos_20: pace(SIZES.movimentos_20, WARMUP, DURATION),
    movimentos_100: pace(SIZES.movimentos_100, WARMUP, DURATION),
  },
  thresholds: {
    'http_req_duration{scenario:movimentos_20}': ['p(95)<500'],
    'http_req_duration{scenario:movimentos_100}': ['p(95)<500'],
    'http_req_failed{scenario:movimentos_20}': ['rate<0.01'],
    'http_req_failed{scenario:movimentos_100}': ['rate<0.01'],
    'dropped_iterations{scenario:movimentos_20}': ['count<1'],
    'dropped_iterations{scenario:movimentos_100}': ['count<1'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
  discardResponseBodies: true,
};

// The iterations look at the status only, and a short page answers 200 in no time: an application on
// the demo data, with 20 movements, would meet every threshold without measuring the list
export function setup() {
  const data = login();
  for (const size of Object.values(SIZES)) {
    const response = get(page(size), data.token, { responseType: 'text' });
    if (response.status !== 200) {
      fail(`size=${size} answered ${response.status}, not a page of movements`);
    }
    const rows = response.json('content.#');
    if (rows !== size) {
      fail(`size=${size} answered ${rows} movements; is the application on perf-db (./load/perf.sh app)?`);
    }
  }
  return data;
}

export default function movimentos(data) {
  get(page(__ENV.SIZE), data.token);
}

export function handleSummary(data) {
  return summarize(data, { movimentos_20: 'movimentos size=20', movimentos_100: 'movimentos size=100' });
}
