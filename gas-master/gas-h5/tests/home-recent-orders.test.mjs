import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { createServer } from 'vite'

// Browser fixtures only: all API requests intercepted, no business writes.
let server, browser, origin
before(async () => {
  assert.ok(process.env.PLAYWRIGHT_MODULE)
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
  server = await createServer({ server: { host: '127.0.0.1', port: 0, strictPort: false }, logLevel: 'error' })
  await server.listen()
  origin = `http://127.0.0.1:${server.httpServer.address().port}`
  browser = await chromium.launch({ headless: true })
})
after(async () => { try { await browser?.close() } finally { await server?.close() } })
const order = id => ({ orderNo: `RECENT-${id}`, stationName: `测试站点${id}`, status: 'PAID', gasType: 'CNG', gunNo: 1, payAmount: '100.00', createTime: '2026-12-09 10:00:00' })
async function fixture(t, profile = {}) {
  const context = await browser.newContext({ viewport: { width: 390, height: 844 } })
  t.after(() => context.close())
  await context.addInitScript(() => localStorage.setItem('h5_token', 'fixture-token'))
  const page = await context.newPage()
  page.setDefaultTimeout(8000)
  const state = { calls: [], errors: [], unexpected: [], profile: { memberId: 1, role: 'MEMBER', phoneBound: true, ...profile } }
  state.reply = route => route.fulfill({ json: { code: 0, rows: [order(1), order(2)] } })
  await page.route('**/api/**', route => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    if (url.pathname === '/api/h5/s/workbench') return route.fulfill({ json: { code: 0, data: { myShift: false, activeShift: null } } })
    if (url.pathname === '/api/h5/c/me') return route.fulfill({ json: { code: 0, data: state.profile } })
    if (url.pathname === '/api/h5/c/order/list') { state.calls.push(Object.fromEntries(url.searchParams)); return state.reply(route) }
    state.unexpected.push(url.pathname)
    return route.abort()
  })
  page.on('pageerror', error => state.errors.push(error.message))
  t.after(() => { assert.deepEqual(state.errors, []); assert.deepEqual(state.unexpected, []) })
  return { page, state }
}

test('home shows two recent orders, wraps at 320px and links to orders', async t => {
  const { page, state } = await fixture(t)
  await page.goto(`${origin}/index`)
  await page.locator('.recent-order').nth(1).waitFor()
  assert.deepEqual(state.calls, [{ page: '1', size: '2' }])
  assert.equal(await page.locator('.recent-order').count(), 2)
  assert.equal(await page.locator('.recent-order').first().getAttribute('href'), '/order/RECENT-1')
  assert.match(await page.locator('.recent-order').first().innerText(), /待使用/)
  for (const width of [320, 390, 768]) {
    await page.setViewportSize({ width, height: 844 })
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
    const box = await page.locator('.recent-orders').boundingBox()
    assert.ok(box.y + box.height < 770)
  }
  await page.getByRole('link', { name: '查看全部' }).click()
  await page.waitForURL(`${origin}/orders`)
})

test('failed recent orders stop until retry and distinguish empty data', async t => {
  const { page, state } = await fixture(t)
  state.reply = route => route.fulfill({ json: { code: 500, msg: '暂不可用' } })
  await page.goto(`${origin}/index`)
  await page.getByText('订单暂时加载失败', { exact: true }).waitFor()
  await page.waitForTimeout(250)
  assert.equal(state.calls.length, 1)
  assert.equal(await page.getByText('暂无订单', { exact: true }).count(), 0)
  state.reply = route => route.fulfill({ json: { code: 0, rows: [] } })
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await page.getByText('暂无订单', { exact: true }).waitFor()
  assert.equal(state.calls.length, 2)
})

test('late response from previous identity cannot replace current orders', async t => {
  const { page, state } = await fixture(t)
  let held, signal
  const started = new Promise(resolve => { signal = resolve })
  state.reply = route => { held = route; signal() }
  await page.goto(`${origin}/index`)
  await started
  state.reply = route => route.fulfill({ json: { code: 0, rows: [order(9)] } })
  await page.evaluate(async () => {
    const { useAuthStore } = await import('/src/stores/auth.js')
    useAuthStore().$patch({ token: 'new-fixture-token', me: { memberId: 2, role: 'MEMBER', phoneBound: true } })
    localStorage.setItem('h5_token', 'new-fixture-token')
  })
  await page.locator('.recent-order[href="/order/RECENT-9"]').waitFor()
  await held.fulfill({ json: { code: 0, rows: [order(1)] } })
  await page.waitForTimeout(150)
  assert.equal(await page.locator('.recent-order').count(), 1)
  assert.equal(await page.locator('.recent-order').getAttribute('href'), '/order/RECENT-9')
})

test('unbound and work identities do not request consumer orders', async t => {
  for (const profile of [{ phoneBound: false }, { role: 'STAFF' }, { role: 'STATION_ADMIN' }]) {
    const { page, state } = await fixture(t, profile)
    await page.goto(`${origin}/index`)
    await page.locator('.header-role').filter({ hasText: profile.role === 'STAFF' ? '加气员' : profile.role === 'STATION_ADMIN' ? '站点管理员' : '消费者' }).waitFor()
    await page.waitForTimeout(150)
    assert.equal(await page.locator('.recent-orders').count(), 0)
    assert.equal(state.calls.length, 0)
  }
})

test('HTTP 200 proxy page keeps the retry action available', async t => {
  const { page, state } = await fixture(t)
  state.reply = route => route.fulfill({ contentType: 'text/html', body: '<html>Maintenance</html>' })
  await page.goto(origin + '/index')
  await page.getByText('订单暂时加载失败', { exact: true }).waitFor()
  state.reply = route => route.fulfill({ json: { code: 0, rows: [order(7)] } })
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await page.locator('.recent-order[href="/order/RECENT-7"]').waitFor()
})
