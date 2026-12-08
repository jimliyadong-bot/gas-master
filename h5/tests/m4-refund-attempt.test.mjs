import test from 'node:test'
import assert from 'node:assert/strict'
import { loadRefundAttempt, retainRefundAttempt } from '../src/utils/refund-attempt.js'

const context = { memberId: 30, orderNo: 'ORDER-1' }
const key = 'a'.repeat(32)
const createKey = () => key
function memory() {
  const entries = new Map()
  return { entries, getItem: k => entries.get(k) ?? null, setItem: (k, v) => entries.set(k, v) }
}
test('persist exact immutable command before it can be submitted', () => {
  const storage = memory()
  const attempt = retainRefundAttempt(storage, context, ' 退款 ', createKey)
  assert.equal(attempt.reason, ' 退款 ')
  assert.equal(attempt.requestKey, key)
  assert.equal(attempt.memberId, '30')
  assert.ok(Object.isFrozen(attempt))
  assert.deepEqual(loadRefundAttempt(storage, context), attempt)
  assert.deepEqual(Object.keys(attempt).sort(), ['memberId', 'orderNo', 'reason', 'requestKey', 'version'])
})
test('refresh and retry reuse original key, never generate a replacement', () => {
  const storage = memory()
  retainRefundAttempt(storage, context, '退款', createKey)
  const retry = retainRefundAttempt(storage, { memberId: '30', orderNo: 'ORDER-1' }, '退款', () => { throw Error('must not generate') })
  assert.equal(retry.requestKey, key)
})
test('a changed reason is not silently normalized or overwritten', () => {
  const storage = memory()
  retainRefundAttempt(storage, context, '退款 ', createKey)
  assert.throws(() => retainRefundAttempt(storage, context, '退款', createKey))
  assert.equal(loadRefundAttempt(storage, context).reason, '退款 ')
})
test('different members and orders cannot recover each other’s command', () => {
  const storage = memory()
  retainRefundAttempt(storage, context, '退款', createKey)
  assert.equal(loadRefundAttempt(storage, { ...context, memberId: 31 }), null)
  assert.equal(loadRefundAttempt(storage, { ...context, orderNo: 'ORDER-2' }), null)
})
test('corrupt or mismatched saved data is preserved, not replaced', () => {
  for (const corrupt of ['{broken', 'null', '[]', '{}']) {
    const storage = memory()
    retainRefundAttempt(storage, context, '退款', createKey)
    const [name] = storage.entries.keys()
    storage.entries.set(name, corrupt)
    assert.throws(() => retainRefundAttempt(storage, context, '退款', createKey))
    assert.equal(storage.entries.get(name), corrupt)
  }
})
test('injected identity, key, schema version or extra fields fail closed', () => {
  for (const change of [{ memberId: '31' }, { orderNo: 'ORDER-2' }, { requestKey: key.toUpperCase() }, { version: 2 }, { amount: 88 }]) {
    const storage = memory()
    const saved = retainRefundAttempt(storage, context, '退款', createKey)
    const [name] = storage.entries.keys()
    const corrupt = JSON.stringify({ ...saved, ...change })
    storage.entries.set(name, corrupt)
    assert.throws(() => retainRefundAttempt(storage, context, '退款', createKey))
    assert.equal(storage.entries.get(name), corrupt)
  }
})
test('storage read or write failures never return a submit command', () => {
  assert.throws(() => retainRefundAttempt({ getItem() { throw Error('denied') } }, context, '退款', createKey))
  assert.throws(() => retainRefundAttempt({ getItem: () => null, setItem() { throw Error('quota') } }, context, '退款', createKey))
})
test('silent write loss fails readback and forbids submission', () => {
  assert.throws(() => retainRefundAttempt({ getItem: () => null, setItem() {} }, context, '退款', createKey))
})
test('post-write read failure preserves a command recoverable on refresh', () => {
  const storage = memory()
  const read = storage.getItem
  let reads = 0
  storage.getItem = k => { if (++reads === 2) throw Error('readback unavailable'); return read(k) }
  assert.throws(() => retainRefundAttempt(storage, context, '退款', createKey))
  storage.getItem = read
  assert.equal(retainRefundAttempt(storage, context, '退款', () => { throw Error('must not replace') }).requestKey, key)
})
test('reject invalid scope, reason and generated keys before writing', () => {
  const storage = memory()
  for (const memberId of [null, true, 0, -1, 1.5, Number.MAX_SAFE_INTEGER + 1, '030']) {
    assert.throws(() => retainRefundAttempt(storage, { ...context, memberId }, '退款', createKey))
  }
  for (const reason of ['', ' ', '\n', 'x'.repeat(256), 'a\u0085', 88]) {
    assert.throws(() => retainRefundAttempt(storage, context, reason, createKey))
  }
  assert.throws(() => retainRefundAttempt(storage, context, '退款', () => 'short'))
  assert.equal(storage.entries.size, 0)
})
