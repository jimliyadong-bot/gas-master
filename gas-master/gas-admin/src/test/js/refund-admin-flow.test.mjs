import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { webcrypto } from 'node:crypto'
Object.defineProperty(globalThis, 'crypto', { value: webcrypto, configurable: true })
const encode = text => 'data:text/javascript;base64,' + Buffer.from(text).toString('base64')
const storeUrl = encode(await readFile(new URL('../../main/resources/static/gas/refund-attempt.js', import.meta.url), 'utf8'))
const store = await import(storeUrl)
const flowText = await readFile(new URL('../../main/resources/static/gas/refund-flow.js', import.meta.url), 'utf8')
const { createAdminRefundFlow } = await import(encode(flowText.replace("'./refund-attempt.js'", JSON.stringify(storeUrl))))
const owner = { actorId: '40', orderNo: 'ORDER-1' }
const key = 'a'.repeat(32)
const paid = () => ({ orderNo: 'ORDER-1', orderStatus: 'PAID', payAmount: 88, latest: null, requested: null, canApply: true })
const deferred = () => { let resolve; const promise = new Promise(r => { resolve = r }); return { promise, resolve } }
function fixture() {
  const values = new Map(), calls = []; let tail = Promise.resolve(), held = false, current = true
  const storage = { getItem: name => values.get(name) ?? null, setItem(name, value) { values.set(name, value) }, removeItem() { assert.fail('no cleanup') } }
  const locks = { request(name, options, action) {
    assert.equal(name, store.adminRefundAttemptKey(owner) + ':lock'); assert.equal(options.mode, 'exclusive')
    const next = tail.then(async () => { held = true; try { return await action() } finally { held = false } })
    tail = next.catch(() => {}); return next
  } }
  const api = { actorId: '40', canSubmit: true, query: async (order, key) => { calls.push(['query', order, key]); return paid() },
    apply: async (order, body) => { assert.equal(held, true); calls.push(['apply', order, body]); return { status: 'PROCESSING' } }, close() { calls.push(['close']) } }
  const options = { storage, locks, api, context: owner, assertPage: () => { if (!current) throw Error('fixture changed') }, confirm: async () => true }
  return { storage, values, locks, api, options, calls, set current(value) { current = value }, get held() { return held }, flow: () => createAdminRefundFlow(options) }
}
test('lock covers query, confirmation, requery, durable readback and two-field POST', async () => {
  const f = fixture(); f.options.confirm = async view => {
    assert.ok(f.held); assert.ok(Object.isFrozen(view)); assert.ok(Object.isFrozen(view.summary)); assert.equal(view.summary.payAmount, '88'); return true
  }
  f.api.apply = async (order, body) => {
    assert.ok(f.held); assert.deepEqual(Object.keys(body).sort(), ['reason', 'requestKey'])
    assert.equal(store.loadAdminRefundAttempt(f.storage, owner).requestKey, body.requestKey)
    assert.equal(body.reason, '  原因  '); f.calls.push(['apply']); return { status: 'PROCESSING' }
  }
  const result = await f.flow().submit('  原因  ')
  assert.equal(result.receipt.status, 'PROCESSING'); assert.equal(f.calls.filter(x => x[0] === 'query').length, 2)
  assert.equal(f.values.size, 1)
})
test('cancellation never persists or posts', async () => {
  const f = fixture(); f.options.confirm = async () => false
  assert.deepEqual(await f.flow().submit('原因'), { cancelled: true }); assert.equal(f.values.size, 0)
  assert.equal(f.calls.filter(x => x[0] === 'apply').length, 0)
})
test('changed facts during confirmation reject before writing', async () => {
  const f = fixture(); let changed = false
  f.options.confirm = async () => { changed = true; return true }
  f.api.query = async () => ({ ...paid(), payAmount: changed ? 89 : 88 })
  await assert.rejects(f.flow().submit('原因'), /已变化/); assert.equal(f.values.size, 0)
})
test('unknown POST result retains the original command and replays the exact key/reason', async () => {
  const f = fixture(); f.api.apply = async (order, body) => { f.calls.push(['apply', order, body]); throw Error('fixture timeout') }
  const flow = f.flow(); await assert.rejects(flow.submit('原原因'))
  const original = store.loadAdminRefundAttempt(f.storage, owner)
  await assert.rejects(flow.submit('新原因'), /原原因/)
  await assert.rejects(flow.submit('原原因'))
  const posts = f.calls.filter(x => x[0] === 'apply'); assert.equal(posts.length, 2)
  assert.deepEqual(posts[0][2], posts[1][2]); assert.equal(posts[1][2].requestKey, original.requestKey)
})
test('two flows sharing the lock cannot mint separate commands after uncertain submission', async () => {
  const f = fixture(); const first = f.flow(), second = f.flow()
  f.api.apply = async (order, body) => { f.calls.push(['apply', order, body]); throw Error('fixture unknown') }
  const results = await Promise.allSettled([first.submit('原因'), second.submit('原因')])
  assert.ok(results.every(x => x.status === 'rejected'))
  const posts = f.calls.filter(x => x[0] === 'apply'); assert.equal(posts.length, 2); assert.deepEqual(posts[0][2], posts[1][2])
})
test('no Web Locks means read-only; no framework token also blocks writes', async () => {
  const f = fixture(); f.options.locks = null
  const flow = f.flow(); assert.equal((await flow.inspect()).attempt, null)
  await assert.rejects(flow.submit('原因'), /Web Locks/); assert.equal(f.values.size, 0)
  f.options.locks = f.locks; f.api.canSubmit = false
  await assert.rejects(f.flow().submit('原因'), /安全令牌/); assert.equal(f.values.size, 0)
})
test('read-only fallback rejects storage changed while query was in flight', async () => {
  const f = fixture(); f.options.locks = null
  f.api.query = async () => { store.retainAdminRefundAttempt(f.storage, owner, '另一页', () => key); return paid() }
  await assert.rejects(f.flow().inspect(), /命令已变化/)
})
test('page invalidation during confirmation prevents storage and POST and never revives', async () => {
  const f = fixture(); f.options.confirm = async () => { f.current = false; return true }
  const flow = f.flow(); await assert.rejects(flow.submit('原因'), /页面已失效/); f.current = true
  await assert.rejects(flow.inspect(), /页面已失效/); assert.equal(f.values.size, 0)
})
test('a false page guard permanently invalidates the flow without doing work', async () => {
  const f = fixture(); let current = false; f.options.assertPage = () => current
  const flow = f.flow(); await assert.rejects(flow.inspect(), /页面已失效/); current = true
  await assert.rejects(flow.submit('原因'), /页面已失效/); assert.equal(f.values.size, 0)
  assert.equal(f.calls.filter(x => x[0] === 'query').length, 0)
})
test('queued lock callback rechecks page ownership before any work', async () => {
  const f = fixture(); const gate = deferred()
  f.options.locks = { request: async (name, options, action) => { await gate.promise; return action() } }
  const pending = f.flow().inspect(); f.current = false; gate.resolve()
  await assert.rejects(pending, /页面已失效/); assert.equal(f.calls.filter(x => x[0] === 'query').length, 0)
})
test('late POST response after close is ignored without removing the saved command', { timeout: 2000 }, async () => {
  const f = fixture(); const entered = deferred(), gate = deferred()
  f.api.apply = async () => { entered.resolve(); return gate.promise }
  const flow = f.flow(); const pending = flow.submit('原因'); await entered.promise; flow.close()
  await assert.rejects(pending, /页面已失效/); assert.ok(store.loadAdminRefundAttempt(f.storage, owner))
  gate.resolve({ status: 'SUCCESS' })
})
test('close aborts a pending confirmation and releases the lock without waiting for the dialog', { timeout: 2000 }, async () => {
  const f = fixture(); const entered = deferred(), dialog = deferred(); let signal
  f.options.confirm = async (view, cancellation) => { signal = cancellation; entered.resolve(); return dialog.promise }
  const flow = f.flow(); const pending = flow.submit('原因'); await entered.promise; flow.close()
  await assert.rejects(pending, /页面已失效/); assert.equal(signal.aborted, true)
  const next = createAdminRefundFlow({ ...f.options, api: { ...f.api } })
  assert.equal((await next.inspect()).attempt, null); assert.equal(f.values.size, 0)
  dialog.resolve(true)
})
test('close releases a lock held by a hung read without waiting for the network', { timeout: 2000 }, async () => {
  const f = fixture(); const entered = deferred(), network = deferred()
  f.api.query = async () => { entered.resolve(); return network.promise }
  const flow = f.flow(); const pending = flow.inspect(); await entered.promise; flow.close()
  await assert.rejects(pending, /页面已失效/)
  const next = createAdminRefundFlow({ ...f.options, api: { ...f.api, query: async () => paid() } })
  assert.equal((await next.inspect()).attempt, null); network.resolve(paid())
})
test('storage failure prevents POST', async () => {
  const f = fixture(); f.storage.setItem = () => { throw Error('fixture quota') }
  await assert.rejects(f.flow().submit('原因')); assert.equal(f.calls.filter(x => x[0] === 'apply').length, 0)
})
test('explicit confirmed final failure replaces under lock and queries the original key', async () => {
  const f = fixture(); store.retainAdminRefundAttempt(f.storage, owner, '原原因', () => key)
  const row = { refundNo: 'RF-1', status: 'FAILED', orderStatus: 'PAID', reviewRequired: false, amount: 88 }
  f.api.query = async (order, requested) => { assert.ok(f.held); assert.equal(requested, key); return { ...paid(), requested: row, latest: row } }
  const result = await f.flow().submit('新原因', { newAfterFailure: true })
  assert.notEqual(result.attempt.requestKey, key); assert.equal(result.attempt.reason, '新原因')
})
test('empty requested response cannot authorize replacement', async () => {
  const f = fixture(); store.retainAdminRefundAttempt(f.storage, owner, '原因', () => key)
  await assert.rejects(f.flow().submit('新原因', { newAfterFailure: true }))
  assert.equal(store.loadAdminRefundAttempt(f.storage, owner).requestKey, key)
  assert.equal(f.calls.filter(x => x[0] === 'apply').length, 0)
})
for (const scenario of [
  { name: 'first inspection cannot open confirmation after close', closeAtRead: 2, replacement: false, confirmations: 0 },
  { name: 'second inspection cannot create a command after close', closeAtRead: 4, replacement: false, confirmations: 1 },
  { name: 'second inspection cannot replace a command after close', closeAtRead: 4, replacement: true, confirmations: 1 }
]) {
  test(scenario.name, async () => {
    const f = fixture(); const slot = store.adminRefundAttemptKey(owner)
    if (scenario.replacement) {
      store.retainAdminRefundAttempt(f.storage, owner, '原原因', () => key)
      const row = { refundNo: 'RF-1', status: 'FAILED', orderStatus: 'PAID', reviewRequired: false, amount: 88 }
      f.api.query = async () => ({ ...paid(), latest: row, requested: row })
    }
    const original = f.values.get(slot); let reads = 0, writes = 0, confirmations = 0, closes = 0
    f.options.confirm = async () => { confirmations++; return true }
    const flow = f.flow(); const read = f.storage.getItem, write = f.storage.setItem
    f.storage.getItem = name => {
      const value = read(name)
      // Final inspection read: close after the callee returns but before submit resumes.
      if (++reads === scenario.closeAtRead) queueMicrotask(() => { closes++; flow.close() })
      return value
    }
    f.storage.setItem = (name, value) => { writes++; write(name, value) }
    await assert.rejects(flow.submit('新原因', { newAfterFailure: scenario.replacement }), /页面已失效/)
    // close also releases the outer waiter; drain the actual callback before checking side effects.
    await f.locks.request(slot + ':lock', { mode: 'exclusive' }, async () => {})
    assert.equal(closes, 1); assert.equal(confirmations, scenario.confirmations)
    assert.equal(writes, 0); assert.equal(f.values.get(slot), original)
    assert.equal(f.calls.filter(x => x[0] === 'apply').length, 0)
  })
}
test('wrong owner, mismatched response order or malformed projection fail closed', async () => {
  const f = fixture(); assert.throws(() => createAdminRefundFlow({ ...f.options, context: { ...owner, actorId: '41' } }))
  for (const value of [{ ...paid(), orderNo: 'OTHER' }, { ...paid(), canApply: 'true' }, { ...paid(), latest: {} }]) {
    f.api.query = async () => value; await assert.rejects(f.flow().submit('原因')); assert.equal(f.values.size, 0)
  }
})
