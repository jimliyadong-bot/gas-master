import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { createServer } from 'vite'

// Real Vue/Vant in a browser; all business APIs intercepted, no backend or database.
let server, browser, origin
before(async () => {
  assert.ok(process.env.PLAYWRIGHT_MODULE, 'Set PLAYWRIGHT_MODULE to installed playwright-core/index.mjs')
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
  server = await createServer({ server: { host: '127.0.0.1', port: 0, proxy: { '/api': { target: 'http://127.0.0.1:1' } } }, logLevel: 'error' })
  await server.listen()
  origin = `http://127.0.0.1:${server.httpServer.address().port}`
  browser = await chromium.launch({ headless: true })
})
after(async () => { try { await browser?.close() } finally { await server?.close() } })

const row = n => ({ orderNo: `ORD-${n}`, stationName: '测试站', status: 'COMPLETED', gasType: 'CNG', gunNo: 1, payAmount: '70.00' })
async function fixture(t, overrides = {}) {
  const context = await browser.newContext({ viewport: { width: 390, height: 900 }, hasTouch: true })
  t.after(() => context.close())
  await context.addInitScript(() => localStorage.setItem('h5_token', 'browser-fixture-only'))
  const state = { bound: true, role: 'MEMBER', meFail: false, meCalls: 0, pages: [], errors: [], unexpected: [], ...overrides }
  state.reply = async route => route.fulfill({ json: { code: 0, rows: [row(1)] } })
  await context.route('**/api/**', async route => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    if (url.pathname === '/api/h5/c/me') {
      state.meCalls++
      return route.fulfill({ json: state.meFail && state.meCalls > (state.meFailAfter || 0) ? { code: 500, msg: '身份读取失败' } : { code: 0, data: { memberId: 1, role: state.role, phoneBound: state.bound } } })
    }
    if (url.pathname === '/api/h5/s/workbench') return route.fulfill({ json: { code: 0, data: { myShift: false, activeShift: null } } })
    if (url.pathname === '/api/h5/c/order/list') {
      state.pages.push(Number(url.searchParams.get('page')))
      return state.reply(route)
    }
    state.unexpected.push(url.pathname)
    return route.abort('blockedbyclient')
  })
  const page = await context.newPage()
  page.setDefaultTimeout(8000)
  page.on('pageerror', e => state.errors.push(e.message))
  t.after(() => { assert.deepEqual(state.errors, []); assert.deepEqual(state.unexpected, []) })
  return { page, state }
}
const stable = page => page.waitForTimeout(400) // Old bug issues requests every ~20ms.
const failure = route => route.fulfill({ json: { code: 500, msg: '请先绑定手机号' } })
const retry = page => page.getByRole('button', { name: '订单加载失败，点击重试', exact: true })

test('unbound consumer is routed to binding without any order requests', async t => {
  const { page, state } = await fixture(t, { bound: false })
  await page.goto(`${origin}/orders`)
  await page.waitForURL(`${origin}/bind`)
  await page.getByPlaceholder('请输入 11 位手机号').waitFor()
  await stable(page)
  assert.deepEqual(state.pages, [])
  assert.equal(state.meCalls, 2) // Orders guard, then binding guard.
  state.bound = true
  await page.goto(`${origin}/orders`)
  await page.locator('.order-card').waitFor()
  assert.deepEqual(state.pages, [1])
})

test('staff cannot trigger the consumer order API', async t => {
  const { page, state } = await fixture(t, { role: 'STAFF' })
  await page.goto(`${origin}/orders`)
  await page.waitForURL(`${origin}/index`)
  await page.getByRole('button', { name: '员工工作台', exact: true }).waitFor()
  await stable(page)
  assert.deepEqual(state.pages, [])
})

test('identity failure stops and only explicit retry resumes', async t => {
  // Allow the router identity check, then fail the page's own access check.
  const { page, state } = await fixture(t, { meFail: true, meFailAfter: 1 })
  await page.goto(`${origin}/orders`)
  await page.getByText('身份信息加载失败，请重试').waitFor()
  await stable(page)
  assert.equal(state.meCalls, 2)
  assert.deepEqual(state.pages, [])
  state.meFail = false
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await page.locator('.order-card').waitFor()
  assert.equal(state.meCalls, 3)
  assert.deepEqual(state.pages, [1])
})

for (const kind of ['business', 'network']) {
  test(`${kind} failure stops auto-load, no unhandled rejection, retry stays on page 1`, async t => {
    const { page, state } = await fixture(t)
    state.reply = kind === 'business' ? failure : route => route.abort('failed')
    await page.goto(`${origin}/orders`)
    await retry(page).waitFor()
    await stable(page)
    assert.deepEqual(state.pages, [1])
    assert.equal(await page.getByText('暂无订单', { exact: true }).count(), 0)
    state.reply = route => route.fulfill({ json: { code: 0, rows: [row(1)] } })
    await retry(page).click()
    await page.locator('.order-card').waitFor()
    await stable(page)
    assert.deepEqual(state.pages, [1, 1])
    assert.equal(await page.locator('.order-card').count(), 1)
  })
}

test('failed second page retains rows and retry does not skip or duplicate a page', async t => {
  const { page, state } = await fixture(t)
  state.reply = route => state.pages.length === 1
    ? route.fulfill({ json: { code: 0, rows: Array.from({ length: 10 }, (_, i) => row(i)) } })
    : failure(route)
  await page.goto(`${origin}/orders`)
  await page.locator('.order-card').nth(9).waitFor()
  await page.evaluate(() => window.scrollTo(0, document.body.scrollHeight))
  await retry(page).waitFor()
  await stable(page)
  assert.deepEqual(state.pages, [1, 2])
  assert.equal(await page.locator('.order-card').count(), 10)
  state.reply = route => route.fulfill({ json: { code: 0, rows: [row(10)] } })
  await retry(page).click()
  await page.locator('.order-card').nth(10).waitFor()
  assert.deepEqual(state.pages, [1, 2, 2])
  assert.equal(await page.locator('.order-card').count(), 11)
})

test('pull-refresh failure also stops auto-load and retry restarts page 1', async t => {
  const { page, state } = await fixture(t)
  await page.goto(`${origin}/orders`)
  await page.locator('.order-card').waitFor()
  state.reply = failure
  const session = await page.context().newCDPSession(page)
  await session.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [{ x: 180, y: 300 }] })
  for (let y = 320; y <= 740; y += 30) {
    await session.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: [{ x: 180, y }] })
  }
  await session.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] })
  await retry(page).waitFor()
  await stable(page)
  assert.deepEqual(state.pages, [1, 1])
  state.reply = route => route.fulfill({ json: { code: 0, rows: [row(2)] } })
  await retry(page).click()
  await page.locator('.order-card[href="/order/ORD-2"]').waitFor()
  assert.deepEqual(state.pages, [1, 1, 1])
  assert.equal(await page.locator('.order-card').count(), 1)
})
