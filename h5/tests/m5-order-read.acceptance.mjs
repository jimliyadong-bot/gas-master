import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { join } from 'node:path'
import { writeFile } from 'node:fs/promises'

// Actual Thymeleaf/shared assets/HTTP/CSRF/Excel. No intercepted API or injected session.
let input = ''
for await (const chunk of process.stdin) input += chunk
const f = JSON.parse(input); input = ''
const url = new URL(f.backend)
assert.ok(url.protocol === 'http:' && url.hostname === '127.0.0.1')
const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
let browser, context, auditCount = 0
const headers = { Accept: 'application/json', 'X-Requested-With': 'XMLHttpRequest' }
try {
  browser = await chromium.launch({ headless: true })
  context = await browser.newContext({ acceptDownloads: true })
  const login = await context.request.post(f.backend + '/login', { headers, form: { username: f.login, password: f.password, rememberMe: 'false' } })
  assert.equal((await login.json()).code, 0); auditCount++
  await context.request.get(f.backend + '/index')
  const page = await context.newPage(); page.setDefaultTimeout(20000)
  const errors = []; page.on('pageerror', () => errors.push('pageerror'))
  await page.goto(f.backend + '/gas/order')
  await page.waitForFunction(() => window.jQuery?.('#bootstrap-table').bootstrapTable('getData').length === 2)
  assert.ok((await page.locator('#bootstrap-table').innerText()).includes(f.completed))
  assert.ok(!(await page.locator('#bootstrap-table').innerText()).includes(f.foreign))
  await page.locator('[name="orderNo"]').fill(f.completed)
  await page.locator('#search-orders').click()
  await page.waitForFunction(() => window.jQuery('#bootstrap-table').bootstrapTable('getData').length === 1)
  await page.locator('[name="orderNo"]').fill('')
  await page.locator('#search-orders').click()
  await page.waitForFunction(() => window.jQuery('#bootstrap-table').bootstrapTable('getData').length === 2)
  const downloading = page.waitForEvent('download')
  await page.locator('#export-orders').click()
  await (await downloading).saveAs(join(f.output, 'orders.xlsx'))
  await page.screenshot({ path: join(f.output, 'order-list.png'), fullPage: true })
  await page.goto(f.backend + '/gas/order/detail/' + f.completed)
  await page.waitForFunction(() => document.querySelector('#records-message')?.textContent.includes('共1条'))
  assert.ok((await page.locator('#order-status').textContent()).includes('已核销完成'))
  for (const kind of ['VERIFICATIONS', 'LOGS', 'ALLOCATIONS']) {
    const loaded = page.waitForResponse(response => new URL(response.url()).pathname.startsWith('/gas/order/records/') && new URL(response.url()).searchParams.get('kind') === kind)
    await page.locator('#record-kind').selectOption(kind)
    const body = await (await loaded).json(); assert.equal(body.code, 0); assert.ok(body.total > 0)
    await page.waitForFunction(() => !document.querySelector('#records-refresh').disabled)
  }
  await page.screenshot({ path: join(f.output, 'order-detail.png'), fullPage: true })
  await page.goBack()
  await page.waitForFunction(() => window.jQuery?.('#bootstrap-table').bootstrapTable('getData').length === 2)
  const afterBack = page.waitForEvent('download')
  await page.locator('#export-orders').click()
  await (await afterBack).saveAs(join(f.output, 'orders-after-back.xlsx'))
  await page.goto(f.backend + '/gas/order/detail/' + f.processing)
  const refund = page.waitForResponse(response => new URL(response.url()).searchParams.get('kind') === 'REFUNDS')
  await page.locator('#record-kind').selectOption('REFUNDS')
  assert.equal((await (await refund).json()).total, 1)
  await page.waitForFunction(() => document.querySelector('#records-table tbody')?.textContent.includes('<img src=x'))
  assert.equal(await page.locator('#records-table tbody img').count(), 0, 'untrusted reason rendered as text')
  assert.ok(!(await page.locator('#records-table').innerText()).includes('退款成功'))
  await page.screenshot({ path: join(f.output, 'order-refund-history.png'), fullPage: true })
  const denied = await context.request.get(f.backend + '/gas/order/detail/' + f.foreign, { headers })
  assert.notEqual(String((await denied.json()).code), '0')
  assert.deepEqual(errors, [])
  await writeFile(join(f.output, 'passed.json'), JSON.stringify({ passed: true, businessApis: 'REAL', paymentChannel: 'MOCK', browser: 'Chromium', exports: 'DIRECT_SCOPED_XLSX' }))
  console.log('M5 order list/detail/redacted history/scoped Excel real browser PASS')
} finally {
  if (context) {
    await context.request.get(f.backend + '/logout'); auditCount++
    await context.close()
  }
  await browser?.close()
  await writeFile(join(f.output, 'audit-count.txt'), String(auditCount))
}
