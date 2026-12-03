// Tests for the CloudFront Function in spa-rewrite.js. The function is not a module (the
// cloudfront-js-2.0 runtime has no import or export, and Terraform reads the file as text), so the
// test evaluates the file in this context under its real path: the coverage of `node --test`
// then counts these lines against spa-rewrite.js. Run from the repository root:
//   node --test --experimental-test-coverage --test-coverage-include=infra/terraform/site/spa-rewrite.js \
//     --test-reporter=lcov --test-reporter-destination=infra/terraform/site/coverage/lcov.info \
//     infra/terraform/site/spa-rewrite.test.mjs
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import vm from 'node:vm'

const path = fileURLToPath(new URL('./spa-rewrite.js', import.meta.url))
const sandbox = {}
vm.runInNewContext(`${readFileSync(path, 'utf8')}\nthis.handler = handler;`, sandbox, { filename: path })
const { handler } = sandbox

const rewrite = (uri) => handler({ request: { uri, method: 'GET' } })

test('the API paths are left untouched', () => {
  assert.equal(rewrite('/api').uri, '/api')
  assert.equal(rewrite('/api/produtos').uri, '/api/produtos')
})

test('a path that only starts with "api" is a route, not the API', () => {
  assert.equal(rewrite('/apidocs').uri, '/index.html')
})

test('the root and routes without a dot go to index.html', () => {
  assert.equal(rewrite('/').uri, '/index.html')
  assert.equal(rewrite('/products').uri, '/index.html')
  assert.equal(rewrite('/products/').uri, '/index.html')
  assert.equal(rewrite('/reset-password/abc').uri, '/index.html')
})

test('files keep their path', () => {
  assert.equal(rewrite('/assets/index-x.js').uri, '/assets/index-x.js')
  assert.equal(rewrite('/layers.css').uri, '/layers.css')
  assert.equal(rewrite('/favicon.ico').uri, '/favicon.ico')
})

test('the same request object comes back, with its other fields', () => {
  const request = { uri: '/products', method: 'GET', headers: { host: { value: 'example.com' } } }
  const result = handler({ request })
  assert.equal(result, request)
  assert.deepEqual(result.headers, { host: { value: 'example.com' } })
})
