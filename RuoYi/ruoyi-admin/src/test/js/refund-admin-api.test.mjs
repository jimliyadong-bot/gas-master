import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'

// Synthetic browser location; every fetch below is intercepted, never sent to this host.
Object.defineProperty(globalThis, 'location', { value: new URL('http://fixture.invalid/admin'), configurable: true })
// Production file is an unbundled browser ES module; this test needs no npm workspace or server.
const source = await readFile(new URL('../../main/resources/static/gas/refund-api.js', import.meta.url), 'utf8')
const { openAdminRefundApi } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))
const key = 'b'.repeat(32)
const nonce = 'a'.repeat(32)
const command = Object.freeze({ requestKey: key, reason: '  原因保持原样  ' })
const response = data => ({ ok: true, json: async () => ({ code: 0, data }) })
const deferred = () => { let resolve; const promise = new Promise(r => { resolve = r }); return { promise, resolve } }
function fixture(overrides = {}) {
  const calls = []
  let handler = async url => response(url.endsWith('/context') ? { actorId: '40', csrfToken: nonce } : { orderNo: 'ORDER-1' })
  const options = { expectedActorId: '40', csrfToken: 'fixture-framework-token', fetchImpl: async (url, options) => {
    calls.push({ url, options }); return handler(url, options)
  }, ...overrides }
  return { calls, options, set handler(value) { handler = value }, open: () => openAdminRefundApi(options) }
}

test('POST carries both distinct CSRF headers and only the durable command fields', async () => {
  const f = fixture({ basePath: '/ruoyi/' }); const api = await f.open()
  await api.apply('ORDER_1', command)
  const sent = f.calls[1]
  assert.equal(sent.url, 'http://fixture.invalid/ruoyi/gas/refund/order/ORDER_1')
  assert.equal(sent.options.headers['X-CSRF-Token'], 'fixture-framework-token')
  assert.equal(sent.options.headers['X-Refund-Context'], nonce)
  assert.equal(sent.options.headers['X-Refund-Actor'], '40')
  assert.equal(sent.options.headers.Accept, 'application/json')
  assert.equal(sent.options.headers['X-Requested-With'], 'XMLHttpRequest')
  assert.deepEqual(JSON.parse(sent.options.body), command)
  assert.equal(sent.options.credentials, 'same-origin'); assert.equal(sent.options.redirect, 'error'); assert.equal(sent.options.cache, 'no-store')
  assert.ok(!JSON.stringify(api).includes(nonce)); assert.ok(Object.isFrozen(api))
})
test('an HTML base element cannot redirect security headers to another origin', async () => {
  const previous = globalThis.document; globalThis.document = { baseURI: 'https://other.invalid/' }
  try {
    const f = fixture(); const api = await f.open(); await api.apply('ORDER-1', command)
    assert.ok(f.calls.every(call => new URL(call.url).origin === globalThis.location.origin))
  } finally { if (previous === undefined) delete globalThis.document; else globalThis.document = previous }
})
test('GET query pins identity and never places either security token in URL', async () => {
  const f = fixture(); const api = await f.open(); await api.query('ORDER-1', key)
  assert.equal(f.calls[1].url, 'http://fixture.invalid/gas/refund/order/ORDER-1?requestKey=' + key)
  assert.equal(f.calls[1].options.headers['X-Refund-Context'], nonce)
  assert.equal(f.calls[1].options.headers['X-CSRF-Token'], undefined)
  assert.equal(f.calls[1].options.body, undefined)
})
test('missing or invalid framework CSRF token allows reads but never POST', async () => {
  for (const csrfToken of [undefined, '', 'bad\nheader', 'has space']) {
    const f = fixture({ csrfToken }); const api = await f.open(); assert.equal(api.canSubmit, false)
    await api.query('ORDER-1'); await assert.rejects(api.apply('ORDER-1', command), /安全令牌/)
    assert.equal(f.calls.filter(x => x.options.method === 'POST').length, 0)
  }
})
test('never substitutes the refund nonce when the framework filter rejects POST', async () => {
  const f = fixture(); const api = await f.open()
  f.handler = async () => ({ ok: true, json: async () => ({ code: '1', msg: 'fixture CSRF rejection' }) })
  await assert.rejects(api.apply('ORDER-1', command), /结果未确认/)
  assert.equal(f.calls.length, 2); assert.deepEqual(JSON.parse(f.calls[1].options.body), command)
  assert.equal(f.calls[1].options.headers['X-CSRF-Token'], 'fixture-framework-token')
})
test('bootstrap cannot adopt a different actor or a numeric/unsafe identity', async () => {
  for (const actorId of ['41', 40, '040', '9223372036854775808']) {
    const f = fixture(); f.handler = async () => response({ actorId, csrfToken: nonce })
    await assert.rejects(f.open()); assert.equal(f.calls.length, 1)
  }
  const f = fixture({ expectedActorId: 40 }); await assert.rejects(f.open()); assert.equal(f.calls.length, 0)
})
test('large valid actor identity is retained exactly as a string', async () => {
  const id = '9007199254740993'; const f = fixture({ expectedActorId: id })
  f.handler = async () => response({ actorId: id, csrfToken: nonce })
  const api = await f.open(); await api.query('ORDER-1')
  assert.equal(api.actorId, id); assert.equal(f.calls[1].options.headers['X-Refund-Actor'], id)
})
test('rejects off-origin or traversing deployment prefixes before fetching', async () => {
  for (const basePath of ['https://other.invalid', '//other.invalid', '/a/../b', '/a?x=1', '/a\\b']) {
    const f = fixture({ basePath }); await assert.rejects(f.open()); assert.equal(f.calls.length, 0)
  }
})
test('rejects extra authority fields and malformed commands without POST', async () => {
  const f = fixture(); const api = await f.open()
  for (const body of [{ ...command, amount: 1 }, { ...command, actorId: '40' }, { requestKey: 1, reason: 'x' },
    { requestKey: key, reason: '' }, { requestKey: key, reason: '\u0000x' }, { requestKey: key, reason: 'x'.repeat(256) }]) {
    await assert.rejects(api.apply('ORDER-1', body))
  }
  assert.equal(f.calls.length, 1)
})
test('order number and request key cannot alter endpoint or query shape', async () => {
  const f = fixture(); const api = await f.open()
  for (const value of ['', ' ', 'x'.repeat(65), 'x\n', '.', '..', '../context', 'ORDER/1', 'ORDER%2F1']) await assert.rejects(api.query(value))
  await assert.rejects(api.query('ORDER-1', key + '&amount=1')); assert.equal(f.calls.length, 1)
})
test('transport error is sanitized and neither retried nor re-bootstrapped', async () => {
  const f = fixture(); const api = await f.open()
  f.handler = async () => { throw new Error('fixture sensitive transport detail') }
  await assert.rejects(api.apply('ORDER-1', command), error => !error.message.includes('sensitive') && error.message.includes('未确认'))
  assert.equal(f.calls.length, 2); assert.equal(command.reason, '  原因保持原样  ')
})
test('non-success HTTP, invalid JSON and nonzero business codes all remain unconfirmed', async () => {
  for (const result of [{ ok: false }, { ok: true, json: async () => { throw Error('fixture parse') } },
    { ok: true, json: async () => ({ code: 500, msg: 'fixture raw diagnostic' }) }]) {
    const f = fixture(); const api = await f.open(); f.handler = async () => result
    await assert.rejects(api.apply('ORDER-1', command), /结果未确认/); assert.equal(f.calls.length, 2)
  }
})
test('invalidated page rejects late fetch and stays closed after identity ABA', async () => {
  let current = true; const f = fixture({ isCurrent: () => current }); const api = await f.open(); const gate = deferred()
  f.handler = () => gate.promise
  const pending = api.query('ORDER-1'); current = false; gate.resolve(response({ orderNo: 'ORDER-1' }))
  await assert.rejects(pending, /上下文已变化/); current = true
  await assert.rejects(api.query('ORDER-1'), /上下文已变化/); assert.equal(f.calls.length, 2)
})
test('close during JSON decoding rejects the late result', async () => {
  const f = fixture(); const api = await f.open(); const entered = deferred(); const gate = deferred()
  f.handler = async () => ({ ok: true, json: () => { entered.resolve(); return gate.promise } })
  const pending = api.query('ORDER-1'); await entered.promise; api.close(); gate.resolve({ code: 0, data: { orderNo: 'ORDER-1' } })
  await assert.rejects(pending, /上下文已变化/)
})
test('stale bootstrap cannot expose a client to a new page instance', async () => {
  let current = true; const f = fixture({ isCurrent: () => current }); const gate = deferred(); f.handler = () => gate.promise
  const pending = f.open(); current = false; gate.resolve(response({ actorId: '40', csrfToken: nonce }))
  await assert.rejects(pending, /上下文已变化/)
})
