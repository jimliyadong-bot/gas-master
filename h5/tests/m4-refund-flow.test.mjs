import test from 'node:test'
import assert from 'node:assert/strict'
import { createRefundFlow } from '../src/utils/refund-flow.js'
import { loadRefundAttempt, retainRefundAttempt, replaceFailedRefundAttempt } from '../src/utils/refund-attempt.js'
const context = { memberId: 30, orderNo: 'ORDER-1' }
const key = 'a'.repeat(32)
function fixture() {
  const entries = new Map(), requests = [], lockNames = []
  const storage = { getItem: k => entries.get(k) ?? null, setItem: (k, v) => entries.set(k, v) }
  let tail = Promise.resolve(), valid = true
  const identity = { assertCurrent() { if (!valid) throw Error('identity changed') } }
  const locks = { request(name, options, action) { lockNames.push(name); assert.equal(options.mode, 'exclusive'); const result = tail.then(action); tail = result.catch(() => {}); return result } }
  const summary = { orderNo: context.orderNo, orderStatus: 'PAID', canApply: true, latest: null, requested: null }
  const dependencies = { storage, locks, identity, context, assertPage(owner) { assert.deepEqual(owner, context) },
    query: async () => summary, apply: async (...args) => { requests.push(args); return { status: 'PROCESSING' } } }
  return { storage, entries, requests, lockNames, dependencies, summary, invalidate() { valid = false } }
}
function failedSummary() {
  const receipt = { refundNo: 'RF-1', status: 'FAILED', orderStatus: 'PAID', reviewRequired: false }
  return { orderNo: context.orderNo, orderStatus: 'PAID', canApply: true, requested: receipt, latest: { ...receipt } }
}
test('first submit saves a secure key and sends only requestKey/reason with pinned identity', async () => {
  const f = fixture()
  const result = await createRefundFlow(f.dependencies).submit('退款')
  assert.match(result.attempt.requestKey, /^[0-9a-f]{32}$/)
  assert.equal(f.requests[0][0], context.orderNo)
  assert.deepEqual(Object.keys(f.requests[0][1]).sort(), ['reason', 'requestKey'])
  assert.equal(f.requests[0][2], f.dependencies.identity)
  assert.deepEqual(loadRefundAttempt(f.storage, context), result.attempt)
})
test('unknown POST outcome retains original command across a new flow instance', async () => {
  const f = fixture()
  f.dependencies.apply = async () => { throw Error('timeout') }
  await assert.rejects(createRefundFlow(f.dependencies).submit('退款'))
  const saved = loadRefundAttempt(f.storage, context)
  f.dependencies.apply = async (_, body) => { assert.equal(body.requestKey, saved.requestKey); return {} }
  await createRefundFlow(f.dependencies).submit('退款')
  assert.deepEqual(loadRefundAttempt(f.storage, context), saved)
})
test('requested=null and canApply=true cannot turn an existing command into a new key', async () => {
  const f = fixture()
  retainRefundAttempt(f.storage, context, '原原因', () => key)
  const flow = createRefundFlow(f.dependencies)
  await assert.rejects(flow.submit('新原因'))
  await flow.submit('原原因')
  assert.equal(f.requests[0][1].requestKey, key)
})
test('no Web Locks means no query, persistence or POST', async () => {
  const f = fixture(); f.dependencies.locks = null
  await assert.rejects(createRefundFlow(f.dependencies).submit('退款'))
  assert.equal(f.entries.size, 0); assert.equal(f.requests.length, 0)
})
test('no-lock read-only inspection cannot mutate a command and rejects storage changing mid-query', async () => {
  const f = fixture(); f.dependencies.locks = null
  const view = await createRefundFlow(f.dependencies).inspect()
  assert.equal(view.attempt, null); assert.equal(f.entries.size, 0)
  f.dependencies.query = async () => { retainRefundAttempt(f.storage, context, '另一页面', () => key); return f.summary }
  await assert.rejects(createRefundFlow(f.dependencies).inspect())
  assert.equal(f.requests.length, 0)
  assert.equal(loadRefundAttempt(f.storage, context).requestKey, key)
})
test('identity change during query prevents persistence and POST', async () => {
  const f = fixture(); f.dependencies.query = async () => { f.invalidate(); return f.summary }
  await assert.rejects(createRefundFlow(f.dependencies).submit('退款'))
  assert.equal(f.entries.size, 0); assert.equal(f.requests.length, 0)
})
test('route change during query prevents POST', async () => {
  const f = fixture(); let current = true
  f.dependencies.assertPage = () => { if (!current) throw Error('route changed') }
  f.dependencies.query = async () => { current = false; return f.summary }
  await assert.rejects(createRefundFlow(f.dependencies).submit('退款'))
  assert.equal(f.requests.length, 0)
})
test('identity invalidation after POST rejects late UI result but retains key', async () => {
  const f = fixture(); f.dependencies.apply = async () => { f.invalidate(); return { status: 'SUCCESS' } }
  await assert.rejects(createRefundFlow(f.dependencies).submit('退款'))
  assert.ok(loadRefundAttempt(f.storage, context))
})
test('shared browser lock serializes two flow instances to the same persisted command', async () => {
  const f = fixture()
  const [a, b] = await Promise.all([createRefundFlow(f.dependencies).submit('退款'), createRefundFlow(f.dependencies).submit('退款')])
  assert.equal(a.attempt.requestKey, b.attempt.requestKey)
  assert.equal(f.lockNames[0], f.lockNames[1])
  assert.equal(f.requests.length, 2) // Same-key replay, not a claim that the browser cancels duplicate RPCs.
})
test('corrupt storage prevents all network access and is preserved', async () => {
  const f = fixture(); retainRefundAttempt(f.storage, context, '退款', () => key)
  const [name] = f.entries.keys(); f.entries.set(name, '{broken')
  f.dependencies.query = async () => { assert.fail('must not query') }
  await assert.rejects(createRefundFlow(f.dependencies).submit('退款'))
  assert.equal(f.entries.get(name), '{broken'); assert.equal(f.requests.length, 0)
})
test('explicit retry after correlated failure replaces the key without deleting first', async () => {
  const f = fixture(); retainRefundAttempt(f.storage, context, '退款', () => key)
  f.dependencies.query = async (_, requestedKey) => { assert.equal(requestedKey, key); return failedSummary() }
  const result = await createRefundFlow(f.dependencies).submit('再次退款', { newAfterFailure: true })
  assert.notEqual(result.attempt.requestKey, key)
  assert.equal(f.requests[0][1].reason, '再次退款')
  assert.deepEqual(loadRefundAttempt(f.storage, context), result.attempt)
})
test('no auto replacement for unknown, processing, held, stale latest or wrong order', () => {
  for (const mutate of [s => { s.requested = null }, s => { s.requested.status = 'PROCESSING' },
    s => { s.requested.reviewRequired = true }, s => { s.latest.refundNo = 'RF-OTHER' },
    s => { s.orderStatus = 'REFUNDING' }, s => { s.orderNo = 'OTHER' }, s => { s.canApply = false }]) {
    const f = fixture(), old = retainRefundAttempt(f.storage, context, '退款', () => key), summary = failedSummary()
    mutate(summary)
    assert.throws(() => replaceFailedRefundAttempt(f.storage, context, old, summary, '再次退款', () => 'b'.repeat(32)))
    assert.deepEqual(loadRefundAttempt(f.storage, context), old)
  }
})
test('identity is checked again after waiting for a browser lock', async () => {
  const f = fixture(); let release
  f.dependencies.locks.request = async (_, options, action) => {
    await new Promise(resolve => { release = resolve })
    return action()
  }
  f.dependencies.query = async () => { assert.fail('must not query with obsolete identity') }
  const pending = createRefundFlow(f.dependencies).submit('退款')
  f.invalidate(); release()
  await assert.rejects(pending)
  assert.equal(f.entries.size, 0); assert.equal(f.requests.length, 0)
})
test('unavailable secure randomness never falls back to a weak key or POST', async () => {
  const descriptor = Object.getOwnPropertyDescriptor(globalThis, 'crypto')
  const f = fixture()
  try {
    Object.defineProperty(globalThis, 'crypto', { configurable: true, value: { getRandomValues() { throw Error('unavailable') } } })
    await assert.rejects(createRefundFlow(f.dependencies).submit('退款'))
    assert.equal(f.entries.size, 0); assert.equal(f.requests.length, 0)
  } finally {
    if (descriptor) Object.defineProperty(globalThis, 'crypto', descriptor)
    else delete globalThis.crypto
  }
})
test('failure transition write exception preserves original command and forbids POST', async () => {
  const f = fixture(), old = retainRefundAttempt(f.storage, context, '退款', () => key)
  f.dependencies.query = async () => failedSummary()
  f.storage.setItem = () => { throw Error('quota') }
  await assert.rejects(createRefundFlow(f.dependencies).submit('再次退款', { newAfterFailure: true }))
  assert.deepEqual(loadRefundAttempt(f.storage, context), old)
  assert.equal(f.requests.length, 0)
})
