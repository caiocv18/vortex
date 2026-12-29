// Load on the two report endpoints, one scenario each, at a constant arrival rate.
//
// Each report has its own pace. The profit report is a page someone opens now and then, and one
// request of it keeps a database connection for as long as it runs: at the pace of the other
// report it would only measure the queue for the five connections of the pool.
//
// The thresholds are the service level objective, not a description of today's numbers. While the
// reports run one query per product the run is expected to fail them (docs/performance/n-plus-one.md).
import { DURATION, WARMUP, get, scenario, summarize } from './common.js';

// One request of the profit report every LUCRO_EVERY; TIPO_RATE requests per second of the other
const LUCRO_EVERY = __ENV.LUCRO_EVERY || '10s';
const TIPO_RATE = Number(__ENV.TIPO_RATE || 2);
// The seed of the perf profile gives every one of the 10 product types 200 products
const PRODUCT_TYPE_ID = Number(__ENV.PRODUCT_TYPE_ID || 1);

const SCENARIOS = {
  lucro_por_produto: '/api/relatorios/lucro-por-produto',
  produtos_por_tipo: `/api/relatorios/produtos-por-tipo?tipoProdutoId=${PRODUCT_TYPE_ID}`,
};
const LUCRO = { REPORT: 'lucro_por_produto' };
const TIPO = { REPORT: 'produtos_por_tipo' };

export const options = {
  scenarios: {
    // The thresholds below select by scenario name, so the warm-up samples stay out of them
    warmup_lucro: scenario(1, LUCRO_EVERY, '0s', WARMUP, LUCRO),
    warmup_tipo: scenario(TIPO_RATE, '1s', '0s', WARMUP, TIPO),
    lucro_por_produto: scenario(1, LUCRO_EVERY, WARMUP, DURATION, LUCRO),
    produtos_por_tipo: scenario(TIPO_RATE, '1s', WARMUP, DURATION, TIPO),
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

export { login as setup } from './common.js';

export default function report(data) {
  get(SCENARIOS[__ENV.REPORT], data.token);
}

export function handleSummary(data) {
  return summarize(data, { lucro_por_produto: 'lucro-por-produto', produtos_por_tipo: 'produtos-por-tipo' });
}
