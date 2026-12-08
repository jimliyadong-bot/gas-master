import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { join } from 'node:path'
import { writeFile } from 'node:fs/promises'
import { createServer } from 'vite'
let input = ''
for await (const chunk of process.stdin) input += chunk
const f = JSON.parse(input); input = ''
assert.equal(new URL(f.backend).hostname, '127.0.0.1')
const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
const audited = new Set(['/gas/purchase/batch/export', '/gas/purchase/receipt/export', '/gas/purchase/payment/export', '/gas/inventory/pool/export', '/gas/inventory/ledger/export'])
let server, browser, context, page, logged = false, logins = 0, operations = 0, sharedDownloads = 0
const errors = [], dialogs = []
try {
  browser = await chromium.launch({ headless: true })
  context = await browser.newContext({ viewport: { width: 1440, height: 1000 } })
  const auth = await context.request.post(f.backend + '/login', { headers: { 'X-Requested-With': 'XMLHttpRequest', Accept: 'application/json' }, form: { username: f.login, password: f.password, rememberMe: 'false' } })
  assert.equal((await auth.json()).code, 0); logged = true; logins++
  await context.request.get(f.backend + '/index')
  page = await context.newPage(); page.setDefaultTimeout(15000)
  page.on('pageerror', () => errors.push('pageerror'))
  page.on('dialog', async dialog => { dialogs.push('unexpected dialog'); await dialog.dismiss() })
  page.on('request', request => {
    const path = new URL(request.url()).pathname
    if (request.method() === 'POST' && audited.has(path)) operations++
    if (path.includes('/common/download')) sharedDownloads++
  })
  for (const [name, path] of [['batch', '/gas/purchase/batch'], ['receipt', '/gas/purchase/receipt'], ['payment', '/gas/purchase/payment'], ['pool', '/gas/inventory'], ['ledger', '/gas/inventory/ledger'], ['remind', '/gas/remind'], ['trace', '/gas/inventory/trace']]) {
    await page.goto(f.backend + path)
    await page.waitForFunction(() => window.$ && $('#bootstrap-table').bootstrapTable('getData').length > 0)
    if (await page.locator('[data-gas-today]').count()) {
      await Promise.all([page.waitForResponse(r => r.url().endsWith('/list') && r.request().method() === 'POST'), page.locator('[data-gas-today]').click()])
      const dates = await page.locator('input[type="date"]').evaluateAll(inputs => inputs.map(input => input.value))
      assert.ok(dates.length === 2 && /^\d{4}-\d{2}-\d{2}$/.test(dates[0]) && dates[0] === dates[1])
    }
    const rows = await page.evaluate(() => $('#bootstrap-table').bootstrapTable('getData'))
    assert.ok(rows.every(row => String(row.stationId) === f.station), name + ' scoped rows')
    assert.equal(await page.locator('img[src="x"]').count(), 0, 'untrusted text must not become HTML')
    const download = page.waitForEvent('download')
    await page.locator('[data-gas-export]').click()
    await (await download).saveAs(join(f.output, name + '.xlsx'))
    await page.getByText('导出完成，仅包含当前权限与筛选交集内的记录。', { exact: true }).waitFor()
    if (name === 'pool') {
      await page.getByText('批次余量', { exact: true }).click()
      await page.getByText('<img src=x onerror=alert(9)>', { exact: true }).waitFor()
      assert.equal(await page.locator('img[src="x"]').count(), 0)
      await page.screenshot({ path: join(f.output, 'pool-receipt-text.png'), fullPage: true, animations: 'disabled' })
      await page.locator('.layui-layer-close').last().click()
    }
    if (name === 'batch' || name === 'remind') await page.screenshot({ path: join(f.output, name + '.png'), fullPage: true, animations: 'disabled' })
    if (name === 'remind') {
      await page.locator('input[name="stationId"]').fill(f.foreignStation)
      await page.getByText('搜索', { exact: true }).click()
      await page.waitForFunction(() => $('#bootstrap-table').bootstrapTable('getData').length === 0)
    }
  }
  for (const path of ['/gas/purchase/receipt/add', '/gas/purchase/payment/add']) {
    await page.goto(f.backend + path)
    await page.locator('select[name="batchId"]').waitFor()
    const labels = await page.locator('select[name="batchId"] option').allTextContents()
    assert.ok(labels.length > 1 && !labels.some(text => text.includes('-F')), 'scoped parent selector')
  }
  server = await createServer({ cacheDir: join(f.output, 'vite-cache'), server: { host: '127.0.0.1', port: 0, strictPort: true, proxy: { '/api': { target: f.backend, changeOrigin: true } } }, logLevel: 'error' })
  await server.listen()
  const origin = 'http://127.0.0.1:' + server.httpServer.address().port
  const managerContext = await browser.newContext({ viewport: { width: 390, height: 844 } })
  await managerContext.addInitScript(token => localStorage.setItem('h5_token', token), f.token)
  page = await managerContext.newPage(); page.setDefaultTimeout(20000)
  page.on('pageerror', () => errors.push('manager pageerror'))
  await page.goto(origin + '/manager')
  await page.locator('.stock-card').waitFor()
  assert.ok((await page.locator('.stock-main strong').textContent()).includes('-30'))
  assert.equal(await page.locator('.batch-card').count(), 2)
  assert.deepEqual(await page.locator('.stock-metrics strong').allTextContents(), ['100', '10', '120', '0'])
  await page.screenshot({ path: join(f.output, 'manager-overview.png'), fullPage: true })
  await page.locator('.batch-card').filter({ hasText: '<img src=x onerror=alert(9)>' }).click()
  await page.locator('.quota-card strong').waitFor()
  assert.ok((await page.locator('.quota-card strong').textContent()).startsWith('0'))
  assert.equal(await page.locator('img[src="x"]').count(), 0)
  await page.goto(origin + '/manager'); await page.locator('.stock-card').waitFor()
  await managerContext.setOffline(true)
  await page.getByRole('button', { name: '查询 / 刷新', exact: true }).click()
  await page.getByText('网络异常，请恢复连接后刷新工作台', { exact: true }).waitFor()
  assert.equal(await page.locator('.stock-card').count(), 0); assert.equal(await page.locator('.batch-card').count(), 0)
  await managerContext.setOffline(false)
  await page.getByRole('button', { name: '查询 / 刷新', exact: true }).click(); await page.locator('.stock-card').waitFor()
  let oldPageReads = 0
  page.on('request', request => { if (new URL(request.url()).pathname.startsWith('/api/h5/m/')) oldPageReads++ })
  await page.evaluate(() => {
    const original = localStorage.getItem('h5_token')
    for (const value of ['changed-owned-identity', original]) {
      localStorage.setItem('h5_token', value)
      window.dispatchEvent(new StorageEvent('storage', { key: 'h5_token', newValue: value }))
    }
  })
  await page.getByText(/登录身份已变化/).waitFor()
  assert.equal(await page.locator('.stock-card').count(), 0); assert.equal(await page.locator('.batch-card').count(), 0)
  assert.equal(await page.getByRole('button', { name: '新建采购批次', exact: true }).isDisabled(), true)
  await page.getByRole('button', { name: '查询 / 刷新', exact: true }).click()
  assert.equal(oldPageReads, 0, 'ABA cannot reactivate old page')
  await page.screenshot({ path: join(f.output, 'manager-identity-invalid.png'), fullPage: true })
  assert.deepEqual(errors, []); assert.deepEqual(dialogs, []); assert.equal(sharedDownloads, 0)
  await managerContext.close()
  await writeFile(join(f.output, 'passed.json'), JSON.stringify({ businessApis: 'REAL_LOCAL', channels: 'MOCK', browserOAuth: false, managerIdentity: true, sharedDownloads: 0, passed: true }))
  console.log('M5 management real Cookie/CSRF/tables/downloads browser PASS')
} catch (error) {
  console.error(JSON.stringify({ path: page ? new URL(page.url()).pathname : null, errors, dialogs }))
  await page?.screenshot({ path: join(f.output, 'failed.png'), fullPage: true }).catch(() => {})
  throw error
} finally {
  if (logged) { await context.request.get(f.backend + '/logout'); logins++ }
  try { await browser?.close() } finally { try { await server?.close() } finally { await writeFile(join(f.output, 'audit-counts.json'), JSON.stringify({ logins, operations })) } }
}
