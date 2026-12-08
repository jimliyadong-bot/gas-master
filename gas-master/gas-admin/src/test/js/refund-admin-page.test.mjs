import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { readFile, mkdir } from 'node:fs/promises'
import { pathToFileURL } from 'node:url'
// Real Chromium/storage/Web Locks/DOM; all business API calls are intercepted.
// Fixture substitutes Thymeleaf attributes, NOT a test of the Thymeleaf engine or Shiro.
const enabled = !!process.env.PLAYWRIGHT_MODULE
let server, browser, origin
before(async () => {
  if (!enabled) return
  const template = await readFile(new URL('../../main/resources/templates/gas/refund/page.html', import.meta.url), 'utf8')
  server = createServer(async (req, res) => {
    const url = new URL(req.url, 'http://fixture.invalid')
    if (url.pathname === '/gas/refund/page') {
      const html = template.replace(/<head th:replace="[^"]*"><\/head>/, '<head><meta charset="utf-8"><meta name="csrf-token" content="fixture-framework-token"><link rel="stylesheet" href="/css/bootstrap.min.css"></head>')
        .replace('th:attr="data-actor-id=${refundActorId},data-order-no=${refundOrderNo},data-base-path=${refundBasePath}"', 'data-actor-id="40" data-order-no="ORDER-1" data-base-path=""')
        .replace('th:value="${refundOrderNo}"', 'value="ORDER-1"').replace('th:action="@{/gas/refund/page}"', 'action="/gas/refund/page"')
        .replace('th:text="${refundOrderNo}"></strong>', '>ORDER-1</strong>').replace(/<th:block[^>]*\/>/, '')
        .replace('content="fixture-framework-token"', url.searchParams.has('noToken') ? 'content=""' : 'content="fixture-framework-token"')
        .replace('th:src="@{/gas/refund-page.js}"', 'src="/gas/refund-page.js"')
      res.setHeader('Content-Type', 'text/html; charset=utf-8'); res.end(html); return
    }
    const allowed = ['/gas/refund-page.js', '/gas/refund-api.js', '/gas/refund-flow.js', '/gas/refund-attempt.js', '/css/bootstrap.min.css']
    if (!allowed.includes(url.pathname)) { res.writeHead(404); res.end(); return }
    const data = await readFile(new URL('../../main/resources/static' + url.pathname, import.meta.url))
    res.setHeader('Content-Type', url.pathname.endsWith('.js') ? 'text/javascript; charset=utf-8' : 'text/css'); res.end(data)
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve)); origin = `http://127.0.0.1:${server.address().port}`
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
  browser = await chromium.launch({ headless: true })
})
after(async () => { await browser?.close(); if (server) await new Promise(resolve => server.close(resolve)) })
async function fixture({ noLocks = false, corrupt = false, noToken = false } = {}) {
  const context = await browser.newContext({ viewport: { width: 1100, height: 850 } })
  await context.addInitScript(({ noLocks, corrupt }) => {
    if (noLocks) Object.defineProperty(navigator, 'locks', { value: undefined })
    if (corrupt) localStorage.setItem('gas:m4:admin-refund-attempt:40:ORDER-1', '{broken')
  }, { noLocks, corrupt })
  const state = { posts: [], receipt: null, status: 'PAID', drop: false, errors: [] }
  await context.route('**/gas/refund/context', route => route.fulfill({ json: { code: 0, data: { actorId: '40', csrfToken: 'c'.repeat(32) } } }))
  await context.route('**/gas/refund/order/**', async route => {
    const request = route.request()
    if (request.method() === 'POST') {
      const body = request.postDataJSON(); state.posts.push({ body, headers: request.headers() })
      if (state.drop) return route.abort('failed')
      state.status = 'REFUNDING'
      const refundNo = state.key === body.requestKey ? state.receipt.refundNo : 'RF-' + state.posts.length
      state.receipt = { refundNo, status: 'PROCESSING', orderStatus: 'REFUNDING', reviewRequired: false, amount: 88 }
      state.key = body.requestKey
      return route.fulfill({ json: { code: 0, data: state.receipt } })
    }
    const requested = new URL(request.url()).searchParams.get('requestKey') === state.key ? state.receipt : null
    return route.fulfill({ json: { code: 0, data: { orderNo: 'ORDER-1', orderStatus: state.status, payAmount: 88,
      canApply: state.status === 'PAID', latest: state.receipt, requested } } })
  })
  const page = await context.newPage(); page.on('pageerror', error => state.errors.push(error.message))
  await page.goto(origin + '/gas/refund/page' + (noToken ? '?noToken=1' : ''))
  return { context, page, state }
}
const ready = page => page.locator('#refresh-refund:not([disabled])').waitFor()
const saved = page => page.evaluate(() => localStorage.getItem('gas:m4:admin-refund-attempt:40:ORDER-1'))
test('real page confirms text safely, persists and submits both tokens, then displays processing', { skip: !enabled }, async () => {
  const f = await fixture()
  try {
    await ready(f.page); assert.equal(await f.page.locator('#current-order').textContent(), 'ORDER-1')
    await f.page.locator('#apply-refund').click()
    await f.page.getByText('请填写1—255字符的单行退款原因，不得包含控制字符。', { exact: true }).waitFor()
    assert.equal(f.state.posts.length, 0)
    await f.page.locator('#refund-reason').fill('<img src=x onerror="window.bad=true"> 原因')
    await f.page.locator('#apply-refund').click(); await f.page.locator('#refund-confirm[open]').waitFor()
    assert.equal(await f.page.locator('#refund-confirm img').count(), 0)
    assert.equal(f.state.posts.length, 0); assert.equal(await saved(f.page), null)
    await f.page.locator('#confirm-yes').click(); await f.page.getByText('退款处理中，禁止核销；请刷新状态', { exact: true }).waitFor()
    assert.equal(f.state.posts.length, 1); const post = f.state.posts[0]
    assert.deepEqual(Object.keys(post.body).sort(), ['reason', 'requestKey'])
    assert.equal(JSON.parse(await saved(f.page)).requestKey, post.body.requestKey)
    assert.equal(post.headers['x-csrf-token'], 'fixture-framework-token'); assert.equal(post.headers['x-refund-actor'], '40')
    assert.equal(post.headers['x-refund-context'], 'c'.repeat(32)); assert.equal(await f.page.locator('#apply-refund').isDisabled(), true)
    assert.deepEqual(f.state.errors, [])
    if (process.env.GAS_M4_UI_EVIDENCE_DIR) { await mkdir(process.env.GAS_M4_UI_EVIDENCE_DIR, { recursive: true }); await f.page.screenshot({ path: process.env.GAS_M4_UI_EVIDENCE_DIR + '/admin-processing.png', fullPage: true }) }
    await ready(f.page); f.state.status = 'REFUNDED'; f.state.receipt = { ...f.state.receipt, status: 'SUCCESS', orderStatus: 'REFUNDED' }
    await f.page.locator('#refresh-refund').click(); await f.page.getByText('退款成功', { exact: true }).waitFor()
    assert.equal(await f.page.locator('#apply-refund').isDisabled(), true); assert.equal(await f.page.locator('#new-refund').isDisabled(), true)
    assert.equal(JSON.parse(await saved(f.page)).requestKey, post.body.requestKey)
    if (process.env.GAS_M4_UI_EVIDENCE_DIR) await f.page.screenshot({ path: process.env.GAS_M4_UI_EVIDENCE_DIR + '/admin-success.png', fullPage: true })
  } finally { await f.context.close() }
})
test('cancel and owner mutation close the dialog without posting or storing', { skip: !enabled }, async () => {
  const f = await fixture()
  try {
    await ready(f.page); await f.page.locator('#refund-reason').fill('原因'); await f.page.locator('#apply-refund').click()
    await f.page.locator('#confirm-no').click(); await ready(f.page); assert.equal(await saved(f.page), null)
    await f.page.locator('#apply-refund').click(); await f.page.locator('#refund-confirm[open]').waitFor()
    await f.page.evaluate(() => { document.getElementById('refund-page').dataset.actorId = '41' })
    await f.page.locator('#refund-confirm[open]').waitFor({ state: 'hidden' })
    assert.equal(await saved(f.page), null); assert.equal(f.state.posts.length, 0); assert.equal(await f.page.locator('#apply-refund').isDisabled(), true)
    assert.deepEqual(f.state.errors, [])
  } finally { await f.context.close() }
})
test('unknown POST survives reload and retries same key and reason', { skip: !enabled }, async () => {
  const f = await fixture(); f.state.drop = true
  try {
    await ready(f.page); await f.page.locator('#refund-reason').fill('原原因'); await f.page.locator('#apply-refund').click(); await f.page.locator('#confirm-yes').click()
    await f.page.getByText('当前结果未确认。请保留原请求标识和原原因，刷新状态；不要清理记录或改键重试。', { exact: true }).waitFor()
    const original = await saved(f.page); assert.ok(original)
    await f.page.reload(); await ready(f.page); assert.equal(await f.page.locator('#refund-reason').inputValue(), '原原因')
    f.state.drop = false; await f.page.locator('#apply-refund').click(); await f.page.locator('#confirm-yes').click()
    await f.page.getByText('退款处理中，禁止核销；请刷新状态', { exact: true }).waitFor()
    assert.equal(await saved(f.page), original); assert.deepEqual(f.state.posts[0].body, f.state.posts[1].body)
  } finally { await f.context.close() }
})
test('no browser locks is read-only and corrupt storage is never overwritten', { skip: !enabled }, async () => {
  for (const options of [{ noLocks: true }, { noToken: true }, { corrupt: true }]) {
    const f = await fixture(options)
    try {
      await ready(f.page); assert.equal(await f.page.locator('#apply-refund').isDisabled(), true)
      assert.equal(f.state.posts.length, 0); assert.equal(await saved(f.page), options.corrupt ? '{broken' : null)
    } finally { await f.context.close() }
  }
})
test('real cross-tab lock queues inspection until the old confirmation closes', { skip: !enabled }, async () => {
  const f = await fixture()
  try {
    await ready(f.page); await f.page.locator('#refund-reason').fill('旧页面原因')
    await f.page.locator('#apply-refund').click(); await f.page.locator('#refund-confirm[open]').waitFor()
    const second = await f.context.newPage(); await second.goto(origin + '/gas/refund/page')
    await second.waitForFunction(async () => (await navigator.locks.query()).pending.some(lock => lock.name === 'gas:m4:admin-refund-attempt:40:ORDER-1:lock'))
    assert.equal(await second.locator('#refresh-refund').isDisabled(), true)
    await f.page.evaluate(() => { document.getElementById('refund-page').dataset.actorId = '41' })
    await ready(second); assert.equal(await saved(second), null); assert.equal(f.state.posts.length, 0)
    await second.locator('#refund-reason').fill('新页面原因'); await second.locator('#apply-refund').click(); await second.locator('#confirm-yes').click()
    await second.getByText('退款处理中，禁止核销；请刷新状态', { exact: true }).waitFor()
    assert.equal(f.state.posts.length, 1); assert.equal(f.state.posts[0].body.reason, '新页面原因')
    assert.equal(await saved(f.page), await saved(second))
  } finally { await f.context.close() }
})
test('trusted final failure requires explicit new-attempt confirmation and a new key', { skip: !enabled }, async () => {
  const f = await fixture()
  try {
    await ready(f.page); await f.page.locator('#refund-reason').fill('第一次'); await f.page.locator('#apply-refund').click(); await f.page.locator('#confirm-yes').click()
    await f.page.getByText('退款处理中，禁止核销；请刷新状态', { exact: true }).waitFor(); await ready(f.page)
    f.state.status = 'PAID'; f.state.receipt = { ...f.state.receipt, status: 'FAILED', orderStatus: 'PAID' }
    await f.page.locator('#refresh-refund').click(); await f.page.locator('#new-refund:not([disabled])').waitFor()
    await f.page.locator('#refund-reason').fill('新的原因'); await f.page.locator('#new-refund').click()
    assert.equal(f.state.posts.length, 1); await f.page.locator('#confirm-yes').click()
    await f.page.getByText('退款处理中，禁止核销；请刷新状态', { exact: true }).waitFor()
    assert.equal(f.state.posts.length, 2); assert.notEqual(f.state.posts[0].body.requestKey, f.state.posts[1].body.requestKey)
    assert.equal(f.state.posts[1].body.reason, '新的原因')
  } finally { await f.context.close() }
})
test('historical failure cannot label a new unconfirmed command as finally failed', { skip: !enabled }, async () => {
  const f = await fixture()
  try {
    await ready(f.page); await f.page.locator('#refund-reason').fill('R1原因')
    await f.page.locator('#apply-refund').click(); await f.page.locator('#confirm-yes').click()
    await f.page.getByText('退款处理中，禁止核销；请刷新状态', { exact: true }).waitFor(); await ready(f.page)
    f.state.status = 'PAID'; f.state.receipt = { ...f.state.receipt, status: 'FAILED', orderStatus: 'PAID' }
    const oldReceipt = { ...f.state.receipt }, oldKey = f.state.key
    await f.page.locator('#refresh-refund').click(); await f.page.locator('#new-refund:not([disabled])').waitFor()
    f.state.drop = true
    await f.page.locator('#refund-reason').fill('R2原因'); await f.page.locator('#new-refund').click(); await f.page.locator('#confirm-yes').click()
    await f.page.getByText('当前结果未确认。请保留原请求标识和原原因，刷新状态；不要清理记录或改键重试。', { exact: true }).waitFor()
    const command = await saved(f.page), newKey = JSON.parse(command).requestKey
    assert.notEqual(newKey, oldKey); assert.equal(f.state.key, oldKey)
    await f.page.reload(); await ready(f.page)
    assert.equal(await f.page.locator('#request-key').textContent(), newKey)
    assert.equal(await f.page.locator('#refund-state').textContent(), '原请求结果待确认')
    assert.equal(await f.page.locator('#new-refund').isDisabled(), true)
    assert.equal(await f.page.locator('#apply-refund').isDisabled(), false)
    assert.equal(await f.page.locator('#refund-reason').inputValue(), 'R2原因')
    assert.equal(await f.page.locator('#refund-reason').getAttribute('readonly'), '')
    assert.equal(await saved(f.page), command)
    // Explicit order facts retain priority even though R2 still has no associated receipt.
    for (const [status, receipt, label] of [
      ['PAID', { ...oldReceipt, reviewRequired: true }, '需人工核查，禁止发起新退款'],
      ['REFUNDING', { ...oldReceipt, status: 'PROCESSING', orderStatus: 'REFUNDING' }, '退款处理中，禁止核销；请刷新状态'],
      ['REFUNDED', { ...oldReceipt, status: 'SUCCESS', orderStatus: 'REFUNDED' }, '退款成功']
    ]) {
      f.state.status = status; f.state.receipt = receipt
      await f.page.locator('#refresh-refund').click(); await ready(f.page)
      assert.equal(await f.page.locator('#refund-state').textContent(), label)
      assert.equal(await f.page.locator('#apply-refund').isDisabled(), true)
      assert.equal(await f.page.locator('#new-refund').isDisabled(), true)
      assert.equal(await saved(f.page), command)
    }
    // Restore the historical-failure fixture to exercise only same-key retry, not a third command.
    f.state.status = 'PAID'; f.state.receipt = oldReceipt
    await f.page.locator('#refresh-refund').click(); await ready(f.page)
    assert.equal(await f.page.locator('#refund-state').textContent(), '原请求结果待确认')
    if (process.env.GAS_M4_UI_EVIDENCE_DIR) await f.page.screenshot({ path: process.env.GAS_M4_UI_EVIDENCE_DIR + '/admin-unconfirmed-after-failure.png', fullPage: true })
    f.state.drop = false
    await f.page.locator('#apply-refund').click(); await f.page.locator('#confirm-yes').click()
    await f.page.getByText('退款处理中，禁止核销；请刷新状态', { exact: true }).waitFor()
    assert.equal(f.state.posts.length, 3); assert.deepEqual(f.state.posts[1].body, f.state.posts[2].body)
    assert.equal(f.state.posts[2].body.requestKey, newKey); assert.equal(await saved(f.page), command)
    assert.deepEqual(f.state.errors, [])
  } finally { await f.context.close() }
})
