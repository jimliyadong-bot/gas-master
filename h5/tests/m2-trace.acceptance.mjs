import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { writeFile } from 'node:fs/promises'
import { join } from 'node:path'

// Credentials are ephemeral test fixtures supplied only via stdin, never CLI/logs/storage artifacts.
let input = ''
for await (const chunk of process.stdin) input += chunk
const f = JSON.parse(input)
const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
const browser = await chromium.launch({ headless: true })
try {
  const guest = await browser.newContext()
  const denied = await guest.request.post(f.backend + '/gas/inventory/trace/list', { form: {} })
  assert.ok(denied.status() !== 200 || !(await denied.text()).includes('"rows"'), 'anonymous listing must be denied')
  await guest.close()
  const restricted = await browser.newContext()
  const restrictedLogin = await restricted.request.post(f.backend + '/login', { form: { username: f.deniedLogin, password: f.deniedPassword, rememberMe: 'false' } })
  assert.equal((await restrictedLogin.json()).code, 0)
  for (const route of ['/list', '/export', `/${f.orderId}/allocations`, `/${f.orderId}/export`]) {
    const r = await restricted.request.post(f.backend + '/gas/inventory/trace' + route, { headers: { 'X-Requested-With': 'XMLHttpRequest' }, form: {} })
    const text = await r.text()
    assert.ok(!text.includes('"rows"') && !text.includes('"code":0'), 'authenticated user without inventory permission denied')
  }
  await restricted.close()
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 }, reducedMotion: 'reduce' })
  const login = await context.request.post(f.backend + '/login', { form: { username: f.login, password: f.password, rememberMe: 'false' } })
  assert.equal((await login.json()).code, 0, 'fixture admin login')
  await context.request.get(f.backend + '/index')
  const page = await context.newPage()
  const prefix = f.backend + '/gas/inventory/trace'
  await page.goto(prefix)
  const csrf = await page.locator('meta[name="csrf-token"]').getAttribute('content')
  assert.ok(csrf, 'framework CSRF from authenticated index')
  await context.setExtraHTTPHeaders({ 'X-CSRF-Token': csrf, 'X-Requested-With': 'XMLHttpRequest' })
  await page.locator('#bootstrap-table tbody').getByText(f.orderNo, { exact: true }).waitFor()
  assert.ok(!(await page.locator('#bootstrap-table tbody').innerText()).includes(f.otherOrderNo), 'station isolation in rendered table')
  await page.selectOption('[name=pendingOnly]', 'true')
  await Promise.all([page.waitForResponse(r => r.url().endsWith('/trace/list') && r.request().method() === 'POST'), page.getByText('搜索', { exact: true }).click()])
  await page.waitForFunction(({ order, after }) => document.querySelector('#bootstrap-table tbody').innerText.includes(order) !== after, { order: f.orderNo, after: f.after })
  await page.selectOption('[name=pendingOnly]', '')
  await page.selectOption('[name=gasType]', 'LNG')
  await Promise.all([page.waitForResponse(r => r.url().endsWith('/trace/list') && r.request().method() === 'POST'), page.getByText('搜索', { exact: true }).click()])
  await page.waitForFunction(() => !document.querySelector('#bootstrap-table tbody').innerText.includes('CNG'))
  await page.selectOption('[name=gasType]', 'CNG')
  await page.fill('[name=orderNo]', f.orderNo)
  await page.selectOption('[name=accountingVersion]', '2')
  await Promise.all([page.waitForResponse(r => r.url().endsWith('/trace/list') && r.request().method() === 'POST'), page.getByText('搜索', { exact: true }).click()])
  await page.locator('#bootstrap-table tbody').getByText(f.orderNo, { exact: true }).waitFor()
  for (const [field, date] of [['beginDate', '2999-01-01'], ['endDate', '2000-01-01']]) {
    await page.fill(`[name=${field}]`, date)
    const [response] = await Promise.all([page.waitForResponse(r => r.url().endsWith('/trace/list') && r.request().method() === 'POST'), page.getByText('搜索', { exact: true }).click()])
    assert.equal((await response.json()).rows.length, 0, 'original occurrence date filter')
    await page.fill(`[name=${field}]`, '')
  }
  await Promise.all([page.waitForResponse(r => r.url().endsWith('/trace/list') && r.request().method() === 'POST'), page.getByText('搜索', { exact: true }).click()])
  await page.locator('#bootstrap-table tbody').getByText(f.orderNo, { exact: true }).waitFor()
  await page.screenshot({ path: join(f.artifacts, 'summary.png'), fullPage: true })
  for (const kind of ['CONSUME_TOTAL', 'RESERVE_END']) {
    const ledger = await context.request.post(f.backend + '/gas/inventory/ledger/list', { form: { 'params[m5StationScope]': String(f.otherStationId), bizType: kind } })
    const entries = (await ledger.json()).rows
    assert.equal(entries.length, 1); assert.equal(entries[0].bizType, kind); assert.equal(Number(entries[0].orderId), f.orderId)
  }
  const foreignFilter = await context.request.post(prefix + '/list', { form: { stationId: String(f.otherStationId) } })
  assert.equal((await foreignFilter.json()).rows.length, 0, 'client filter intersects server scope')
  const scoped = await context.request.post(prefix + '/list', { form: { scopeStationId: String(f.otherStationId), pageNum: '1', pageSize: '10' } })
  const rows = (await scoped.json()).rows
  assert.equal(rows.length, 1); assert.equal(rows[0].orderNo, f.orderNo)
  assert.equal(Number(rows[0].actualQty), 120); assert.equal(Number(rows[0].pendingQty), f.after ? 0 : 20)
  for (const endpoint of [`/${f.otherOrderId}/allocations`, `/${f.otherOrderId}/export`]) {
    const rejected = await context.request.post(prefix + endpoint, { headers: { 'X-Requested-With': 'XMLHttpRequest' }, form: {} })
    const body = await rejected.text()
    assert.ok(!body.includes(f.otherOrderNo)); assert.ok(body.includes('消耗记录不存在或无权访问'), 'cross-station detail/export denied by scope, not an unrelated error')
  }
  await page.goto(prefix + '/' + f.orderId)
  await page.locator('#bootstrap-table tbody').getByText('核销分摊', { exact: true }).waitFor()
  if (f.after) await page.locator('#bootstrap-table tbody').getByText('补货后补', { exact: true }).waitFor()
  await page.screenshot({ path: join(f.artifacts, 'allocations.png'), fullPage: true })
  for (const [route, file] of [['/export', 'summary.xlsx'], [`/${f.orderId}/export`, 'allocations.xlsx']]) {
    const exported = await context.request.post(prefix + route, { form: { orderNo: f.orderNo } })
    assert.equal(exported.status(), 200)
    assert.ok(exported.headers()['content-type'].includes('application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'))
    await writeFile(join(f.artifacts, file), await exported.body())
  }
  await context.close()
  console.log('M2_TRACE_BROWSER_PASS')
} finally { await browser.close() }
