import test from 'node:test'
import assert from 'node:assert/strict'
import { loadRedeemAttempt, retainRedeemAttempt, clearRedeemAttempt } from '../src/utils/redeem-attempt.js'
const context = { verificationId: 'a'.repeat(32), shiftId: 7 }
const key = `gas:m3:attempt:${context.verificationId}`
function storage() {
  const values = new Map()
  return { values, getItem: k => values.get(k) ?? null, setItem: (k, v) => values.set(k, v), removeItem: k => values.delete(k) }
}
test('M3 unknown outcome retains exactly the original quantity across reload', () => {
  const s = storage()
  const first = retainRedeemAttempt(s, context, '120.00')
  assert.deepEqual(loadRedeemAttempt(s, context), first)
  assert.deepEqual(retainRedeemAttempt(s, context, '120.00'), first)
  assert.throws(() => retainRedeemAttempt(s, context, '121'), /原实际量/)
  assert.equal(loadRedeemAttempt(s, context).actualVolume, '120.00')
  assert.equal(JSON.stringify(first).includes('token'), false)
})
test('M3 corrupt saved payload is never overwritten or removed', () => {
  const s = storage(); s.values.set(key, '{broken')
  assert.throws(() => retainRedeemAttempt(s, context, '120'), /损坏/)
  assert.throws(() => clearRedeemAttempt(s, context), /损坏/)
  assert.equal(s.values.get(key), '{broken')
})
test('M3 wrong shift and invalid saved quantity fail closed', () => {
  const s = storage(); retainRedeemAttempt(s, context, '120')
  assert.throws(() => loadRedeemAttempt(s, { ...context, shiftId: 8 }), /不匹配/)
  s.values.set(key, JSON.stringify({ version: 1, ...context, actualVolume: '-1' }))
  assert.throws(() => loadRedeemAttempt(s, context), /不匹配/)
})
test('M3 storage write/readback failures prevent obtaining a submission payload', () => {
  const s = storage(); s.setItem = () => { throw new Error('quota') }
  assert.throws(() => retainRedeemAttempt(s, context, '120'), /quota/)
  assert.equal(s.values.has(key), false)
  s.setItem = () => {}
  assert.throws(() => retainRedeemAttempt(s, context, '120'), /未保存/)
})
test('M3 known completion removes only its own matching retry record', () => {
  const s = storage(); s.values.set('unrelated', 'keep')
  retainRedeemAttempt(s, context, '120'); clearRedeemAttempt(s, context)
  assert.equal(loadRedeemAttempt(s, context), null)
  assert.equal(s.values.get('unrelated'), 'keep')
  for (const value of ['0', '-1', '1.001', 'NaN', '1e2']) assert.throws(() => retainRedeemAttempt(s, context, value))
})
