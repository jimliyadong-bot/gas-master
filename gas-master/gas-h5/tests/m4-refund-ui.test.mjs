import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { createServer } from 'vite'
import { mkdir } from 'node:fs/promises'
import { join } from 'node:path'

// Browser-only proof: EVERY business API is intercepted; no DB, bank, or real JWT.
const enabled = !!process.env.PLAYWRIGHT_MODULE
let server, browser, origin
before(async () => {
  if (!enabled) return
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
  server = await createServer({ server: { host: '127.0.0.1', port: 0 }, logLevel: 'error' })
  await server.listen(); origin = `http://127.0.0.1:${server.httpServer.address().port}`
  browser = await chromium.launch({ headless: true })
})
after(async () => { try { await browser?.close() } finally { await server?.close() } })
async function fixture({ noLocks = false, corrupt = false, denyWrites = false, collapsed = false } = {}) {
  const context = await browser.newContext({ viewport: { width: 390, height: 1000 } })
  await context.addInitScript(({ noLocks, corrupt, denyWrites }) => {
    localStorage.setItem('h5_token', 'm4-browser-fixture')
    if (noLocks) Object.defineProperty(navigator, 'locks', { value: undefined })
    if (corrupt) localStorage.setItem('gas:m4:refund-attempt:71:M4-ORDER', '{broken')
    if (denyWrites) {
      const original = Storage.prototype.setItem
      Storage.prototype.setItem = function(k, v) { if (k.startsWith('gas:m4:')) throw new Error('fixture quota'); return original.call(this, k, v) }
    }
  }, { noLocks, corrupt, denyWrites })
  const state = { status: 'PAID', receipt: null, key: null, posts: [], tokens: 0, drop: false, hold: false, releases: [], errors: [], unexpected: [] }
  // Completion barriers observe the real Vue handlers, not just network fulfillment.
  await context.route('**/src/views/OrderDetail.vue', async route => {
    const response = await route.fetch(); let source = await response.text()
    const vue = source.match(/from\s+["']([^"']*\/vue\.js[^"']*)["']/)
    assert.ok(vue)
    source = `import { nextTick as __m4Tick } from ${JSON.stringify(vue[1])};\n` + source
    for (const name of ['loadOrder', 'inspectRefund', 'onRefund']) {
      const declaration = `async function ${name}(`
      assert.equal(source.split(declaration).length, 2)
      source = source.replace(declaration, `async function ${name}(...args) {
        try { return await __m4Original_${name}(...args) }
        finally { await __m4Tick(); await __m4Tick(); window.__m4Done ??= {}; window.__m4Done['${name}'] = (window.__m4Done['${name}'] || 0) + 1 }
      }
      async function __m4Original_${name}(`)
    }
    await route.fulfill({ response, body: source })
  })
  state.orderGates = []; state.inspectGates = []
  await context.route('**/api/**', async route => {
    const req = route.request(), url = new URL(req.url()), path = url.pathname
    if (!path.startsWith('/api/')) return route.continue() // Vite source modules are not business APIs.
    const ok = data => route.fulfill({ json: { code: 0, data } })
    if (path === '/api/h5/c/order/list') return route.fulfill({ json: { code: 0, rows: [] } })
    if (path === '/api/h5/c/me') return ok({ role: 'MEMBER', memberId: 71, phoneBound: true })
    if (path === '/api/h5/c/order/M4-ORDER') {
      if (state.holdNextOrder) {
        state.holdNextOrder = false
        const fail = await new Promise(resolve => state.orderGates.push(resolve))
        if (fail) return route.abort('failed')
      }
      if (state.failOrderReads) return route.abort('failed')
      return ok({ memberId: 71, orderNo: 'M4-ORDER', stationName: '模拟站', gasType: 'CNG', gunNo: 1, payAmount: '88.00', orderAmount: '100.00', discountAmount: '12.00', status: state.status })
    }
    if (path === '/api/h5/c/order/M4-ORDER/token') {
      if (state.status !== 'PAID') return route.fulfill({ json: { code: 500, msg: '不可核销' } })
      state.tokens++
      return ok({ token: state.tokens.toString(16).padStart(32, 'a'), remainSeconds: 60, refreshAfterSeconds: 30, expireAtMillis: Date.now() + 60000 })
    }
    if (path === '/api/h5/c/order/M4-ORDER/refund') {
      if (req.method() === 'GET') {
        if (state.failRefundReads) return route.abort('failed')
        if (state.holdNextInspection) {
          state.holdNextInspection = false
          await new Promise(resolve => state.inspectGates.push(resolve))
        }
        const latest = state.receipt ? { ...state.receipt, orderStatus: state.status } : null
        return ok({ orderNo: 'M4-ORDER', orderStatus: state.status, latest,
          requested: url.searchParams.get('requestKey') === state.key ? latest : null,
          canApply: state.status === 'PAID' && !latest?.reviewRequired && (!latest || latest.status === 'FAILED') })
      }
      const body = req.postDataJSON(); state.posts.push(body)
      if (state.hold) await new Promise(resolve => state.releases.push(resolve))
      if (state.drop) return route.abort('failed')
      if (state.key !== body.requestKey) {
        state.key = body.requestKey
        state.receipt = { refundNo: `RF-${state.posts.length}`, status: 'PROCESSING', reviewRequired: false, amount: '88.00' }
      }
      state.status = 'REFUNDING'
      return ok({ ...state.receipt, orderStatus: state.status })
    }
    state.unexpected.push(path)
    return route.fulfill({ status: 500, json: { code: 500, msg: 'unexpected fixture API' } })
  })
  async function page() {
    const p = await context.newPage(); p.setDefaultTimeout(10000)
    p.on('pageerror', error => state.errors.push(error.message))
    await p.goto(`${origin}/order/M4-ORDER`)
    await p.locator('.refund-panel').waitFor()
    if (!collapsed) await p.locator('.refund-panel > summary').click()
    return p
  }
  return { context, state, page, async close() { state.releases.splice(0).forEach(f => f()); state.orderGates.splice(0).forEach(f => f(false)); state.inspectGates.splice(0).forEach(f => f()); await context.close(); assert.deepEqual(state.unexpected, []); assert.deepEqual(state.errors, []) } }
}
async function waitFor(check) { const end = Date.now() + 10000; while (!await check()) { if (Date.now() > end) throw Error('fixture wait timed out'); await new Promise(r => setTimeout(r, 20)) } }
async function prepare(page, reason = '计划变更') {
  await page.locator('.refund-panel textarea, .refund-panel input').fill(reason)
  await page.locator('.refund-submit').click()
  await page.locator('.van-dialog').waitFor()
}
async function confirm(page) { await page.locator('.van-dialog__confirm').click() }
async function screenshot(page, name) {
  if (!process.env.GAS_M4_UI_EVIDENCE_DIR) return
  await mkdir(process.env.GAS_M4_UI_EVIDENCE_DIR, { recursive: true })
  await page.locator('.van-dialog').waitFor({ state: 'hidden' })
  await page.locator('.van-overlay').waitFor({ state: 'hidden' })
  await page.locator('.van-toast').waitFor({ state: 'hidden' })
  await page.evaluate(() => window.scrollTo(0, 0))
  await page.screenshot({ path: join(process.env.GAS_M4_UI_EVIDENCE_DIR, name), fullPage: true })
}
async function saved(page) { return page.evaluate(() => JSON.parse(localStorage.getItem('gas:m4:refund-attempt:71:M4-ORDER'))) }

test('compact order defaults closed, keeps refresh beside QR and preserves the refund draft', { skip: !enabled }, async () => {
  const f = await fixture({ collapsed: true }); const page = await f.page()
  try {
    await page.locator('.dynamic-qr img').waitFor()
    assert.equal(await page.locator('.order-details').getAttribute('open'), null)
    assert.equal(await page.locator('.refund-panel').getAttribute('open'), null)
    assert.equal(await page.locator('.refund-submit').isVisible(), false)
    assert.equal(await page.getByText('订单号', { exact: true }).isVisible(), false)
    assert.equal(await page.getByRole('button', { name: '刷新核销码', exact: true }).count(), 1)
    for (const width of [320, 390, 768, 1440]) {
      await page.setViewportSize({ width, height: 844 })
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth), `overflow at ${width}`)
      const card = await page.locator('.token-card').boundingBox()
      const button = await page.locator('.token-refresh').boundingBox()
      assert.ok(button.x >= card.x && button.x + button.width <= card.x + card.width + 1)
      assert.ok(button.y >= card.y && button.y + button.height <= card.y + card.height)
    }
    const previous = f.state.tokens
    await page.locator('.token-refresh').click()
    await waitFor(() => f.state.tokens > previous)
    await page.locator('.dynamic-qr img').waitFor()
    await page.setViewportSize({ width: 390, height: 844 })
    await screenshot(page, 'compact-collapsed.png')
    await page.locator('.order-details > summary').focus()
    await page.keyboard.press('Enter')
    assert.equal(await page.getByText('订单号', { exact: true }).isVisible(), true)
    await page.locator('.refund-panel > summary').click()
    assert.equal(await page.locator('.refund-refresh').count(), 0)
    assert.equal(await page.locator('.refund-submit').innerText(), '申请退款')
    assert.equal(await page.locator('.refund-submit').isDisabled(), true)
    assert.ok(!(await page.locator('.refund-panel').innerText()).includes('原实付全额'))
    assert.equal(await page.locator('.refund-panel textarea').count(), 1)
    const shortHeight = (await page.locator('.refund-panel textarea').boundingBox()).height
    await page.getByPlaceholder('请输入退款原因').fill('行程变更\n暂时不需要加气\n申请退回本次付款')
    await waitFor(async () => (await page.locator('.refund-panel textarea').boundingBox()).height > shortHeight)
    assert.equal(await page.locator('.refund-submit').isDisabled(), false)
    await page.getByPlaceholder('请输入退款原因').fill('稍后决定')
    await page.locator('.refund-panel > summary').click()
    assert.equal(await page.locator('.refund-submit').isVisible(), false)
    await page.locator('.refund-panel > summary').click()
    assert.equal(await page.getByPlaceholder('请输入退款原因').inputValue(), '稍后决定')
    assert.equal(f.state.posts.length, 0)
    await screenshot(page, 'compact-expanded.png')
    await page.reload(); await page.locator('.dynamic-qr img').waitFor()
    assert.equal(await page.locator('.order-details').getAttribute('open'), null)
    assert.equal(await page.locator('.refund-panel').getAttribute('open'), null)
  } finally { await f.close() }
})

test('refund query failure exposes compact refresh and recovery restores the clean form', { skip: !enabled }, async () => {
  const f = await fixture(); f.state.failRefundReads = true
  const page = await f.page()
  try {
    await page.locator('.refund-progress__text').getByText('查询失败', { exact: true }).waitFor()
    assert.equal(await page.getByRole('button', { name: '刷新退款状态', exact: true }).isVisible(), true)
    assert.equal(await page.locator('.refund-submit').isDisabled(), true)
    assert.equal(await page.locator('.token-card').count(), 0)
    f.state.failRefundReads = false
    await page.locator('.refund-refresh').click()
    await page.locator('.dynamic-qr img').waitFor()
    assert.equal(await page.locator('.refund-refresh').count(), 0)
    assert.equal(f.state.posts.length, 0)
  } finally { await f.close() }
})

test('collapsed refund keeps status polling and never exposes a blocked code', { skip: !enabled }, async () => {
  const f = await fixture({ collapsed: true })
  f.state.status = 'REFUNDING'
  f.state.receipt = { refundNo: 'RF-COLLAPSED', status: 'PROCESSING', reviewRequired: false, amount: '88.00' }
  const page = await f.page()
  try {
    await page.locator('.refund-panel > summary').getByText('退款处理中 · 暂不可核销', { exact: true }).waitFor()
    assert.equal(await page.locator('.refund-submit').isVisible(), false)
    assert.equal(await page.locator('.token-card').count(), 0)
    f.state.status = 'REFUNDED'; f.state.receipt.status = 'SUCCESS'
    await page.locator('.refund-panel > summary').getByText('已退款', { exact: true }).waitFor()
    assert.equal(await page.locator('.refund-panel').getAttribute('open'), null)
    assert.equal(f.state.tokens, 0)
    f.state.status = 'PAID'; f.state.receipt.status = 'FAILED'; f.state.receipt.reviewRequired = true
    await page.reload()
    await page.locator('.refund-panel > summary').getByText('退款结果需核查 · 暂不可核销', { exact: true }).waitFor()
    assert.equal(await page.locator('.token-card').count(), 0)
    assert.equal(f.state.tokens, 0)
  } finally { await f.close() }
})

test('late failed order GET cannot erase a newer successful refresh or its QR', { skip: !enabled }, async () => {
  const f = await fixture()
  f.state.receipt = { refundNo: 'RF-OLD-FAILED', status: 'FAILED', reviewRequired: false, amount: '88.00' }
  const page = await f.page()
  try {
    await page.locator('.dynamic-qr img').waitFor()
    f.state.holdNextOrder = true
    await page.locator('.refund-refresh').click()
    await waitFor(() => f.state.orderGates.length === 1)
    await page.locator('.refund-refresh').click()
    await page.locator('.dynamic-qr img').waitFor()
    const fresh = await page.locator('.dynamic-qr img').getAttribute('src')
    const completed = await page.evaluate(() => window.__m4Done.loadOrder)
    f.state.orderGates.shift()(true)
    await waitFor(async () => await page.evaluate(() => window.__m4Done.loadOrder) > completed)
    assert.equal(await page.locator('.dynamic-qr img').getAttribute('src'), fresh)
    assert.ok(!(await page.locator('.refund-panel').innerText()).includes('状态查询暂不可用'))
    assert.ok(!(await page.locator('.refund-refresh').isDisabled()))
  } finally { await f.close() }
})
test('confirmation cancels inspection loading even when the final order refresh fails', { skip: !enabled }, async () => {
  const f = await fixture(); const page = await f.page(), other = await f.page()
  try {
    await other.locator('.token-card').waitFor() // Ensure its initial query cannot consume our gate.
    await prepare(page)
    f.state.holdNextInspection = true
    await other.evaluate(() => localStorage.setItem('gas:m4:refund-attempt:71:M4-ORDER', JSON.stringify({
      version: 1, memberId: '71', orderNo: 'M4-ORDER', requestKey: 'a'.repeat(32), reason: '计划变更'
    })))
    await waitFor(() => f.state.inspectGates.length === 1)
    await waitFor(async () => await page.locator('.refund-refresh').count() === 0 || await page.locator('.refund-refresh').isDisabled())
    f.state.failOrderReads = true
    await confirm(page)
    f.state.inspectGates.shift()()
    await waitFor(async () => (await page.evaluate(() => window.__m4Done?.onRefund || 0)) >= 1)
    assert.equal(f.state.posts.length, 1)
    assert.equal((await saved(page)).requestKey, 'a'.repeat(32))
    assert.equal(await page.locator('.token-card').count(), 0)
    assert.ok(!(await page.locator('.refund-refresh').isDisabled()), 'cancelled inspection must release loading ownership')
    f.state.failOrderReads = false
    await page.locator('.refund-refresh').click()
    await waitFor(async () => (await page.locator('.refund-panel').innerText()).includes('退款处理中'))
  } finally { await f.close() }
})
test('unknown before acceptance retains command across reload and suppresses QR even with requested=null', { skip: !enabled }, async () => {
  const f = await fixture(); const page = await f.page()
  try {
    await page.locator('.token-card').waitFor(); f.state.drop = true
    await prepare(page); await confirm(page)
    await waitFor(() => f.state.posts.length === 1)
    await waitFor(async () => await page.locator('.token-card').count() === 0 && !(await page.locator('.refund-refresh').isDisabled()))
    const original = await saved(page)
    await screenshot(page, 'unknown.png')
    await page.reload(); await page.locator('.refund-panel > summary').click(); await page.locator('.refund-submit').waitFor()
    assert.equal(await page.locator('.token-card').count(), 0)
    f.state.drop = false
    await page.locator('.refund-submit').click(); await confirm(page)
    await waitFor(() => f.state.posts.length === 2)
    assert.deepEqual(f.state.posts[0], f.state.posts[1])
    assert.deepEqual(Object.keys(f.state.posts[0]).sort(), ['reason', 'requestKey'])
    assert.equal((await saved(page)).requestKey, original.requestKey)
    assert.equal(await page.locator('.token-card').count(), 0)
  } finally { await f.close() }
})
test('trusted failure gets a new QR and requires explicit confirmation for a different key; success shows no QR', { skip: !enabled }, async () => {
  const f = await fixture(); const page = await f.page()
  try {
    await page.locator('.dynamic-qr img').waitFor(); const oldQr = await page.locator('.dynamic-qr img').getAttribute('src')
    await prepare(page); await confirm(page)
    await waitFor(() => f.state.status === 'REFUNDING')
    await waitFor(async () => !(await page.locator('.refund-refresh').isDisabled()))
    const old = await saved(page)
    f.state.status = 'PAID'; f.state.receipt.status = 'FAILED'
    await page.locator('.refund-refresh').click()
    await page.locator('.token-card').waitFor()
    await page.locator('.dynamic-qr img').waitFor()
    const newQr = await page.locator('.dynamic-qr img').getAttribute('src')
    assert.ok(newQr?.startsWith('data:image'))
    assert.notEqual(newQr, oldQr)
    await prepare(page, '再次申请')
    assert.equal(f.state.posts.length, 1)
    await confirm(page); await waitFor(() => f.state.posts.length === 2)
    assert.notEqual(f.state.posts[1].requestKey, old.requestKey)
    await waitFor(async () => !(await page.locator('.refund-refresh').isDisabled()))
    f.state.status = 'REFUNDED'; f.state.receipt.status = 'SUCCESS'
    await page.locator('.refund-refresh').click()
    await waitFor(async () => (await page.locator('.refund-panel').innerText()).includes('退款已成功'))
    assert.equal(await page.locator('.token-card').count(), 0)
    await screenshot(page, 'success.png')
  } finally { await f.close() }
})
test('held failure cannot restore QR or offer a new attempt', { skip: !enabled }, async () => {
  const f = await fixture(); const page = await f.page()
  try {
    await prepare(page); await confirm(page); await waitFor(() => f.state.status === 'REFUNDING')
    await waitFor(async () => !(await page.locator('.refund-refresh').isDisabled()))
    f.state.receipt.status = 'FAILED'; f.state.receipt.reviewRequired = true
    await page.locator('.refund-refresh').click()
    await waitFor(async () => (await page.locator('.refund-panel').innerText()).includes('需核查'))
    assert.equal(await page.locator('.token-card').count(), 0)
    assert.ok(await page.locator('.refund-submit').isDisabled())
  } finally { await f.close() }
})
test('another attempt’s held/success facts take precedence over an old transport error without deleting its key', { skip: !enabled }, async () => {
  for (const held of [true, false]) {
    const f = await fixture(); const page = await f.page()
    try {
      f.state.drop = true; await prepare(page); await confirm(page)
      await waitFor(() => f.state.posts.length === 1)
      await waitFor(async () => !(await page.locator('.refund-refresh').isDisabled()))
      const original = await saved(page)
      f.state.key = 'b'.repeat(32)
      f.state.receipt = { refundNo: 'OTHER-ATTEMPT', status: held ? 'FAILED' : 'SUCCESS', reviewRequired: held, amount: '88.00' }
      f.state.status = held ? 'REFUNDING' : 'REFUNDED'
      await page.locator('.refund-refresh').click()
      await waitFor(async () => (await page.locator('.refund-panel').innerText()).includes(held ? '需核查' : '退款已成功'))
      assert.deepEqual(await saved(page), original)
      assert.equal(await page.locator('.token-card').count(), 0)
    } finally { await f.close() }
  }
})
test('quota/corrupt storage prevents submission and never resets the saved record', { skip: !enabled }, async () => {
  for (const options of [{ denyWrites: true }, { corrupt: true }]) {
    const f = await fixture(options); const page = await f.page()
    try {
      if (options.denyWrites) { await prepare(page); await confirm(page); await waitFor(async () => !(await page.locator('.refund-refresh').isDisabled())) }
      else { await waitFor(async () => (await page.locator('.refund-panel').innerText()).includes('损坏')); assert.equal(await page.evaluate(() => localStorage.getItem('gas:m4:refund-attempt:71:M4-ORDER')), '{broken') }
      assert.equal(f.state.posts.length, 0)
    } finally { await f.close() }
  }
})
test('without Web Locks read-only status preserves ordinary M3 QR but disables refunds', { skip: !enabled }, async () => {
  const f = await fixture({ noLocks: true }); const page = await f.page()
  try { await page.locator('.token-card').waitFor(); assert.ok(await page.locator('.refund-submit').isDisabled()); assert.equal(f.state.posts.length, 0) }
  finally { await f.close() }
})
test('two tabs use real Web Locks and one persisted key', { skip: !enabled }, async () => {
  const f = await fixture(); const a = await f.page(), b = await f.page()
  try {
    await prepare(a); await prepare(b); f.state.hold = true
    await confirm(a); await waitFor(() => f.state.posts.length === 1)
    await confirm(b)
    await waitFor(async () => await b.locator('.token-card').count() === 0)
    assert.equal(f.state.posts.length, 1)
    f.state.hold = false; f.state.releases.splice(0).forEach(r => r())
    await waitFor(() => f.state.posts.length === 2)
    assert.equal(f.state.posts[0].requestKey, f.state.posts[1].requestKey)
  } finally { await f.close() }
})
test('account switch while confirmation is open prevents POST', { skip: !enabled }, async () => {
  const f = await fixture(); const page = await f.page()
  try {
    await prepare(page)
    await page.evaluate(() => localStorage.setItem('h5_token', 'different-fixture-account'))
    await confirm(page)
    await waitFor(async () => (await page.locator('body').innerText()).includes('登录身份已变化'))
    assert.equal(f.state.posts.length, 0)
  } finally { await f.close() }
})
test('cross-tab account change closes an already-open refund confirmation', { skip: !enabled }, async () => {
  const f = await fixture(); const page = await f.page(), other = await f.page()
  try {
    await prepare(page)
    await other.evaluate(() => localStorage.setItem('h5_token', 'different-fixture-account'))
    await waitFor(async () => (await page.locator('body').innerText()).includes('登录身份已变化'))
    await page.locator('.van-dialog').waitFor({ state: 'hidden' })
    assert.equal(f.state.posts.length, 0)
  } finally { await f.close() }
})
test('identity changes during POST cannot display a late receipt; original command survives', { skip: !enabled }, async () => {
  const f = await fixture(); const page = await f.page()
  try {
    f.state.hold = true; await prepare(page); await confirm(page); await waitFor(() => f.state.posts.length === 1)
    const original = await saved(page)
    await page.evaluate(() => localStorage.setItem('h5_token', 'different-fixture-account'))
    f.state.hold = false; f.state.releases.splice(0).forEach(r => r())
    await waitFor(async () => (await page.locator('body').innerText()).includes('登录身份已变化'))
    assert.equal(await page.locator('.refund-panel').count(), 0)
    assert.deepEqual(await saved(page), original)
  } finally { await f.close() }
})
