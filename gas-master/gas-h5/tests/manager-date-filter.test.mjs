import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'vite'
import { createServer as netServer } from 'node:net'
import { pathToFileURL } from 'node:url'
import { mkdtemp } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'

// Browser fixtures only; no backend or database connection.
let server, browser, origin, shots
before(async () => {
  assert.ok(process.env.PLAYWRIGHT_MODULE)
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
  const socket = netServer(); await new Promise(resolve => socket.listen(0, '127.0.0.1', resolve))
  const port = socket.address().port; await new Promise(resolve => socket.close(resolve))
  server = await createServer({ server: { host: '127.0.0.1', port, strictPort: true }, logLevel: 'error' })
  await server.listen(); origin = `http://127.0.0.1:${port}`
  browser = await chromium.launch({ headless: true })
  shots = await mkdtemp(join(tmpdir(), 'gas-date-filter-ui-')); console.log(shots)
})
after(async () => { await browser?.close(); await server?.close() })
async function fixture(t) {
  const context = await browser.newContext({ viewport: { width: 390, height: 844 } })
  t.after(() => context.close())
  await context.addInitScript(() => localStorage.setItem('h5_token', 'date-filter-fixture'))
  const page = await context.newPage(); page.setDefaultTimeout(8000)
  const state = { calls: [], errors: [], unexpected: [], supported: true, reply: (route, data) => route.fulfill({ json: { code: 0, data } }) }
  page.on('pageerror', error => state.errors.push(error.message))
  await page.route('**/api/**', route => {
    const request = route.request(), url = new URL(request.url()), path = url.pathname
    if (!path.startsWith('/api/')) return route.continue()
    const ok = data => route.fulfill({ json: { code: 0, data } })
    if (path === '/api/h5/c/me') return ok({ role: 'STATION_ADMIN', memberId: 71, phoneBound: true, bindingId: 8, authVersion: 1, stationId: 7 })
    if (path === '/api/h5/m/overview') return ok({ stationName: '测试加气站', buyerName: '测试采购商', inventory: [
      { poolId: 1, gasType: 'CNG', available: 0, totalIn: 100, reserved: 100, consumed: 0, adjusted: 0 },
      { poolId: 2, gasType: 'LNG', available: 100, totalIn: 100, reserved: 0, consumed: 0, adjusted: 0 }
    ] })
    if (path === '/api/h5/m/batches') {
      const params = Object.fromEntries(url.searchParams); state.calls.push(params)
      return state.reply(route, { rows: [{ batchId: Number(params.page), batchNo: `PB-${params.page}`, gasType: params.gasType || 'CNG', purchaseDate: '2026-12-09', qty: 100, receivedQty: 100, amount: 300 }], total: 21,
        ...(state.supported ? { filters: { beginDate: params.beginDate || '', endDate: params.endDate || '' } } : {}) })
    }
    state.unexpected.push(path); return route.abort()
  })
  t.after(() => { assert.deepEqual(state.errors, []); assert.deepEqual(state.unexpected, []) })
  await page.goto(`${origin}/manager`); await page.locator('.batch-card').waitFor()
  return { page, state }
}
async function openFilters(page) {
  if (await page.locator('.filter-toggle').getAttribute('aria-expanded') === 'false') await page.locator('.filter-toggle').click()
}
async function query(page) {
  await openFilters(page)
  const response = page.waitForResponse(r => new URL(r.url()).pathname === '/api/h5/m/batches')
  await page.getByRole('button', { name: '查询 / 刷新', exact: true }).click(); await response
  await page.locator('.batch-card').waitFor()
}
test('dates and gas reach the API; pagination retains submitted filters until a new query', async t => {
  const { page, state } = await fixture(t)
  await openFilters(page)
  assert.equal(await page.getByPlaceholder('可输入部分批次号').count(), 0)
  assert.ok(!('batchNo' in state.calls[0]))
  await page.getByLabel('开始日期', { exact: true }).fill('2026-12-01')
  await page.getByLabel('结束日期', { exact: true }).fill('2026-12-09')
  await page.getByRole('group', { name: '采购气种' }).getByRole('button', { name: 'LNG', exact: true }).click()
  await query(page)
  assert.deepEqual(state.calls.at(-1), { page: '1', size: '10', gasType: 'LNG', beginDate: '2026-12-01', endDate: '2026-12-09' })
  await openFilters(page)
  await page.getByLabel('开始日期', { exact: true }).fill('2026-12-02')
  await page.getByRole('button', { name: '加载更多', exact: true }).click()
  await page.locator('.batch-card[href="/manager/batches/2"]').waitFor()
  assert.equal(state.calls.at(-1).page, '2'); assert.equal(state.calls.at(-1).beginDate, '2026-12-01')
  await query(page); assert.equal(state.calls.at(-1).page, '1'); assert.equal(state.calls.at(-1).beginDate, '2026-12-02')
  const count = state.calls.length
  await page.getByRole('tab', { name: 'LNG · kg', exact: true }).click()
  assert.equal(state.calls.length, count, 'inventory tabs must not change purchase filters')
})
test('quick ranges use inclusive local dates; reset clears dates and gas', async t => {
  const { page, state } = await fixture(t)
  await openFilters(page)
  await page.clock.setFixedTime(new Date('2026-12-09T12:00:00'))
  await page.getByRole('button', { name: '近7天', exact: true }).click()
  assert.equal(await page.getByLabel('开始日期', { exact: true }).inputValue(), '2026-12-03')
  assert.equal(await page.getByLabel('结束日期', { exact: true }).inputValue(), '2026-12-09')
  await query(page)
  await openFilters(page)
  await page.getByRole('button', { name: '本月', exact: true }).click()
  assert.equal(await page.getByLabel('开始日期', { exact: true }).inputValue(), '2026-12-01')
  await page.getByRole('group', { name: '采购气种' }).getByRole('button', { name: 'CNG', exact: true }).click()
  await page.getByRole('button', { name: '重置', exact: true }).click()
  await page.locator('.batch-card').waitFor()
  assert.deepEqual(state.calls.at(-1), { page: '1', size: '10', gasType: '', beginDate: '', endDate: '' })
})
test('reversed dates do not query; old backend cannot silently return unfiltered results', async t => {
  const { page, state } = await fixture(t)
  await openFilters(page)
  await page.getByLabel('开始日期', { exact: true }).fill('2026-12-10')
  await page.getByLabel('结束日期', { exact: true }).fill('2026-12-09')
  await page.getByRole('alert').filter({ hasText: '开始日期不能晚于结束日期' }).waitFor()
  assert.ok(await page.getByRole('button', { name: '查询 / 刷新', exact: true }).isDisabled())
  assert.equal(state.calls.length, 1)
  state.supported = false
  await page.getByLabel('开始日期', { exact: true }).fill('2026-12-01')
  await page.getByRole('button', { name: '查询 / 刷新', exact: true }).click()
  await page.getByText('暂时无法按日期查询，请稍后重试', { exact: true }).waitFor()
  assert.equal(await page.locator('.batch-card').count(), 0)
  await page.getByRole('button', { name: '重置', exact: true }).click()
  await page.locator('.batch-card').waitFor()
})
test('compact query card fits mobile widths with usable native date inputs', async t => {
  const { page } = await fixture(t)
  await openFilters(page)
  await page.getByLabel('开始日期', { exact: true }).fill('2026-12-01')
  await page.getByLabel('结束日期', { exact: true }).fill('2026-12-09')
  for (const width of [320, 390, 768]) {
    await page.setViewportSize({ width, height: 844 })
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1))
    for (const label of ['开始日期', '结束日期']) {
      const box = await page.getByLabel(label, { exact: true }).boundingBox(); assert.ok(box.width >= 90)
    }
    await page.screenshot({ path: join(shots, `manager-date-${width}.png`), fullPage: true })
  }
})

test('collapsed list shows short references and completion; load-more preserves rows and retries the same page', async t => {
  const { page, state } = await fixture(t)
  assert.equal(await page.locator('.filter-toggle').getAttribute('aria-expanded'), 'false')
  assert.equal(await page.locator('.batch-filters').isVisible(), false)
  assert.match(await page.locator('.filter-toggle').innerText(), /全部日期 · 全部气种/)
  assert.equal(await page.locator('.batch-progress__bar').count(), 0)
  assert.match(await page.locator('.batch-card').innerText(), /已到齐/)
  state.reply = route => route.fulfill({ json: { code: 500, msg: '临时不可用' } })
  await page.getByRole('button', { name: '加载更多', exact: true }).click()
  await page.getByRole('button', { name: '重试加载', exact: true }).waitFor()
  assert.equal(await page.locator('.batch-card').count(), 1)
  assert.match(await page.locator('.batch-card').innerText(), /PB-1/)
  let release, started
  const pending = new Promise(resolve => { started = resolve })
  state.reply = (route, data) => { release = () => route.fulfill({ json: { code: 0, data: { ...data, total: 3, rows: [
    { batchId: 1, batchNo: 'PB-1', purchaseDate: '2026-12-09', gasType: 'CNG', amount: 300, qty: 100, receivedQty: 100 },
    { batchId: 2, batchNo: 'PB123456789abcdef', purchaseDate: '2026-12-08', gasType: 'LNG', amount: 200, qty: 100, receivedQty: 50 }
  ] } } }); started() }
  const button = page.getByRole('button', { name: '重试加载', exact: true })
  await button.click(); await pending
  await page.locator('.batch-more button').dispatchEvent('click')
  assert.deepEqual(state.calls.map(call => call.page), ['1', '2', '2'])
  assert.equal(await page.locator('.batch-card').count(), 1)
  await release()
  await page.locator('.batch-card[href="/manager/batches/2"]').waitFor()
  assert.equal(await page.locator('.batch-card').count(), 2, 'overlapping rows must be deduplicated')
  assert.equal(await page.locator('.batch-progress__bar').count(), 1)
  assert.match(await page.locator('.batch-card').nth(1).innerText(), /批次尾号 · 89abcdef/)
  assert.doesNotMatch(await page.locator('.batch-card').nth(1).innerText(), /PB1234567/)
  assert.ok((await page.locator('.batch-card').first().boundingBox()).height < 115)
  await page.locator('#batch-heading').click()
  for (const width of [320, 390]) {
    await page.setViewportSize({ width, height: 844 })
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1))
    await page.screenshot({ path: join(shots, `compact-batches-${width}.png`), fullPage: true })
  }
})
test('a new filter query replaces the list and rejects late load-more results', async t => {
  const { page, state } = await fixture(t)
  let held, signal
  const requested = new Promise(resolve => { signal = resolve })
  state.reply = (route, data) => { held = { route, data }; signal() }
  await page.getByRole('button', { name: '加载更多', exact: true }).click(); await requested
  state.reply = (route, data) => route.fulfill({ json: { code: 0, data: { ...data, total: 1, rows: [{ batchId: 9, batchNo: 'FILTERED-9', purchaseDate: '2026-12-09', gasType: 'LNG', amount: 9, qty: 9, receivedQty: 0 }] } } })
  await openFilters(page)
  await page.getByRole('group', { name: '采购气种' }).getByRole('button', { name: 'LNG', exact: true }).click()
  await query(page)
  await page.locator('.batch-card[href="/manager/batches/9"]').waitFor()
  await held.route.fulfill({ json: { code: 0, data: held.data } })
  await page.waitForTimeout(150)
  assert.equal(await page.locator('.batch-card').count(), 1)
  assert.equal(await page.locator('.batch-card').getAttribute('href'), '/manager/batches/9')
  assert.match(await page.locator('.filter-toggle').innerText(), /全部日期 · LNG/)
  assert.equal(await page.getByRole('button', { name: '加载更多', exact: true }).count(), 0)
})
