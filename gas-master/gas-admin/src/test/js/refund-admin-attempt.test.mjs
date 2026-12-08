import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { webcrypto } from 'node:crypto'
const source = await readFile(new URL('../../main/resources/static/gas/refund-attempt.js', import.meta.url), 'utf8')
const { adminRefundAttemptKey: slot, loadAdminRefundAttempt: load, retainAdminRefundAttempt: retain,
  replaceFailedAdminRefundAttempt: replace } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))
const context = { actorId: '40', orderNo: 'ORDER-1' }
const firstKey = 'a'.repeat(32), nextKey = 'b'.repeat(32)
function storage() {
  const values = new Map(); const writes = []
  return { values, writes, getItem: key => values.get(key) ?? null,
    setItem(key, value) { writes.push({ key, value }); values.set(key, value) },
    removeItem() { assert.fail('no removal is permitted') } }
}
function failed() {
  const row = { refundNo: 'RF-1', status: 'FAILED', orderStatus: 'PAID', reviewRequired: false }
  return { orderNo: 'ORDER-1', orderStatus: 'PAID', canApply: true, requested: { ...row }, latest: { ...row } }
}
test('persist exact owner/key/reason and read back a frozen minimal command', () => {
  const s = storage(); const saved = retain(s, context, '  原因原样  ', () => firstKey)
  assert.deepEqual(saved, { version: 1, actorId: '40', orderNo: 'ORDER-1', requestKey: firstKey, reason: '  原因原样  ' })
  assert.ok(Object.isFrozen(saved)); assert.deepEqual(load(s, context), saved); assert.ok(Object.isFrozen(load(s, context)))
  assert.equal(s.writes.length, 1)
})
test('reuse original command, never generate a fresh key on retry or edit its reason', () => {
  const s = storage(); retain(s, context, '原原因', () => firstKey)
  const generate = () => assert.fail('retry must not generate a key')
  assert.equal(retain(s, context, '原原因', generate).requestKey, firstKey)
  assert.throws(() => retain(s, context, '新原因', generate)); assert.equal(s.writes.length, 1)
})
test('ADMIN owners and orders have distinct slots, never the customer namespace', () => {
  const s = storage(); retain(s, context, '原因', () => firstKey)
  assert.equal(load(s, { ...context, actorId: '41' }), null)
  assert.equal(load(s, { ...context, orderNo: 'ORDER-2' }), null)
  assert.ok(slot(context).startsWith('gas:m4:admin-refund-attempt:'))
  assert.notEqual(slot(context), 'gas:m4:refund-attempt:40:ORDER-1')
})
test('unsafe/numeric identities, traversal and overflow fail without storage access', () => {
  const s = { getItem() { assert.fail('invalid scope must not read storage') } }
  for (const actorId of [40, '040', '0', '9223372036854775808']) assert.throws(() => load(s, { ...context, actorId }))
  for (const orderNo of ['../context', '.', 'ORDER/1', '']) assert.throws(() => load(s, { ...context, orderNo }))
  assert.ok(slot({ ...context, actorId: '9007199254740993' }).includes('9007199254740993'))
})
test('corrupt, cross-owner, extra-field and invalid records are never overwritten', () => {
  for (const mutate of [() => '{broken', value => JSON.stringify({ ...value, actorId: '41' }),
    value => JSON.stringify({ ...value, csrfToken: 'forbidden' }), value => JSON.stringify({ ...value, version: 2 }),
    value => JSON.stringify({ ...value, reason: '\u0000bad' })]) {
    const s = storage(); const original = retain(s, context, '原因', () => firstKey)
    const raw = mutate(original); s.values.set(slot(context), raw)
    assert.throws(() => retain(s, context, '原因', () => nextKey)); assert.equal(s.values.get(slot(context)), raw)
    assert.equal(s.writes.length, 1)
  }
})
test('read error cannot be interpreted as missing data', () => {
  let writes = 0
  const s = { getItem() { throw Error('fixture read failure') }, setItem() { writes++ } }
  assert.throws(() => retain(s, context, '原因', () => firstKey)); assert.equal(writes, 0)
})
test('write failure does not return a command', () => {
  const s = storage(); s.setItem = () => { throw Error('fixture quota failure') }
  assert.throws(() => retain(s, context, '原因', () => firstKey)); assert.equal(s.values.size, 0)
})
test('silent write loss or changed readback cannot acknowledge persistence', () => {
  for (const value of [null, 'unexpected saved data']) {
    let reads = 0; const s = { getItem: () => ++reads === 1 ? null : value, setItem() {} }
    assert.throws(() => retain(s, context, '原因', () => firstKey))
  }
})
test('post-write read failure keeps the saved original rather than clearing it', () => {
  const s = storage(); const read = s.getItem; let reads = 0
  s.getItem = key => { if (++reads === 2) throw Error('fixture readback failure'); return read(key) }
  assert.throws(() => retain(s, context, '原因', () => firstKey)); s.getItem = read
  assert.equal(load(s, context).requestKey, firstKey)
})
test('default generation uses WebCrypto and saves a 32-lowercase-hex key', () => {
  const previous = Object.getOwnPropertyDescriptor(globalThis, 'crypto')
  Object.defineProperty(globalThis, 'crypto', { value: webcrypto, configurable: true })
  try { assert.match(retain(storage(), context, '原因').requestKey, /^[0-9a-f]{32}$/) }
  finally { if (previous) Object.defineProperty(globalThis, 'crypto', previous); else delete globalThis.crypto }
})
test('missing secure randomness cannot create a volatile fallback command', () => {
  const previous = Object.getOwnPropertyDescriptor(globalThis, 'crypto'); const s = storage()
  Object.defineProperty(globalThis, 'crypto', { value: undefined, configurable: true })
  try { assert.throws(() => retain(s, context, '原因')); assert.equal(s.writes.length, 0) }
  finally { if (previous) Object.defineProperty(globalThis, 'crypto', previous); else delete globalThis.crypto }
})
test('invalid reason or key fails before a write', () => {
  const s = storage()
  for (const reason of ['', ' ', '\n', 'x'.repeat(256)]) assert.throws(() => retain(s, context, reason, () => firstKey))
  for (const key of ['bad', 'A'.repeat(32), 123]) assert.throws(() => retain(s, context, '原因', () => key))
  assert.equal(s.writes.length, 0)
})
test('explicit replacement requires matching final failure and a distinct new key', () => {
  const s = storage(); const old = retain(s, context, '原原因', () => firstKey)
  const next = replace(s, context, old, failed(), '新原因', () => nextKey)
  assert.equal(next.requestKey, nextKey); assert.equal(next.reason, '新原因'); assert.ok(Object.isFrozen(next))
  assert.deepEqual(load(s, context), next); assert.equal(s.writes.length, 2)
})
test('empty/held/processing/success/stale summaries cannot authorize replacing a command', () => {
  const variants = [null, { orderNo: 'ORDER-1', canApply: true },
    ...[summary => { summary.orderNo = 'ORDER-2' }, summary => { summary.canApply = false },
      summary => { summary.orderStatus = 'REFUNDING' }, summary => { summary.requested = null },
      summary => { summary.requested.status = 'PROCESSING' }, summary => { summary.latest.status = 'SUCCESS' },
      summary => { summary.latest.refundNo = 'OTHER' }, summary => { summary.latest.reviewRequired = true },
      summary => { summary.requested.reviewRequired = true }].map(mutate => { const summary = failed(); mutate(summary); return summary })]
  for (const summary of variants) {
    const s = storage(); const old = retain(s, context, '原因', () => firstKey); const raw = s.getItem(slot(context))
    assert.throws(() => replace(s, context, old, summary, '新原因', () => nextKey))
    assert.equal(s.getItem(slot(context)), raw); assert.equal(s.writes.length, 1)
  }
})
test('changed stored command or reused key blocks replacement without writing', () => {
  const s = storage(); const old = retain(s, context, '原因', () => firstKey)
  assert.throws(() => replace(s, context, { ...old, requestKey: nextKey }, failed(), '新原因', () => nextKey))
  assert.throws(() => replace(s, context, { ...old, reason: '不同' }, failed(), '新原因', () => nextKey))
  for (const changes of [{ actorId: '41' }, { orderNo: 'ORDER-2' }, { version: 2 }]) {
    assert.throws(() => replace(s, context, { ...old, ...changes }, failed(), '新原因', () => nextKey))
  }
  assert.throws(() => replace(s, context, old, failed(), '新原因', () => firstKey)); assert.equal(s.writes.length, 1)
})
test('failed replacement write preserves original; failed readback preserves what was actually written', () => {
  const s = storage(); const old = retain(s, context, '原因', () => firstKey); const write = s.setItem
  s.setItem = () => { throw Error('fixture write failure') }
  assert.throws(() => replace(s, context, old, failed(), '新原因', () => nextKey)); assert.deepEqual(load(s, context), old)
  s.setItem = write; const read = s.getItem; let reads = 0
  s.getItem = key => { if (++reads === 2) throw Error('fixture readback failure'); return read(key) }
  assert.throws(() => replace(s, context, old, failed(), '新原因', () => nextKey)); s.getItem = read
  assert.equal(load(s, context).requestKey, nextKey); assert.equal(load(s, context).reason, '新原因')
})
