import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { join } from 'node:path'
import { writeFile } from 'node:fs/promises'
import { createServer } from 'vite'

// Real Vue/HTTP/JWT/DB. Server-issued owned-fixture JWT is supplied via stdin, not a browser OAuth claim.
let input = ''
for await (const chunk of process.stdin) input += chunk
const f = JSON.parse(input); input = ''
assert.equal(new URL(f.backend).hostname, '127.0.0.1')
const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
let browser, server, page
const networkFailures = []
try {
  server = await createServer({ cacheDir: join(f.output, 'vite-cache'), server: { host: '127.0.0.1', port: 0, strictPort: true, proxy: { '/api': { target: f.backend, changeOrigin: true } } }, logLevel: 'error' })
  await server.listen()
  const origin = 'http://127.0.0.1:' + server.httpServer.address().port
  browser = await chromium.launch({ headless: true })
  const context = await browser.newContext({ viewport: { width: 390, height: 844 } })
  await context.addInitScript(token => localStorage.setItem('h5_token', token), f.token)
  page = await context.newPage(); page.setDefaultTimeout(20000)
  page.on('requestfailed', request => networkFailures.push({ path: new URL(request.url()).pathname, error: request.failure()?.errorText }))
  const errors = []; page.on('pageerror', () => errors.push('pageerror'))
  await page.goto(origin + '/staff')
  await page.getByTestId('pending-orders').getByText(f.orderNo, { exact: true }).waitFor()
  assert.equal(await page.getByText(f.foreign, { exact: true }).count(), 0)
  assert.ok((await page.getByTestId('shift-summary').textContent()).includes('120'))
  await page.locator('select').selectOption('ALL')
  await page.getByText('退款处理中，禁止核销', { exact: true }).waitFor()
  assert.equal(await page.locator('.pending-row').count(), 3)
  await page.screenshot({ path: join(f.output, 'staff-pending.png'), fullPage: true })
  await page.getByRole('button', { name: '结束当班并生成汇总', exact: true }).click()
  await page.getByRole('button', { name: '确认', exact: true }).click()
  await page.getByText('本人交班摘要 · 已存档', { exact: true }).waitFor()
  assert.equal(await page.getByTestId('pending-orders').count(), 0)
  assert.equal(await page.locator('.history-row').count(), 1)
  const summary = await page.getByTestId('shift-summary').textContent()
  assert.ok(summary.includes(f.shiftId) && summary.includes('120') && summary.includes('280'))
  await page.locator('.van-dialog').waitFor({ state: 'hidden' })
  await page.locator('.van-toast').waitFor({ state: 'hidden' })
  await page.screenshot({ path: join(f.output, 'staff-handover.png'), fullPage: true })
  await page.reload()
  if (!await page.locator('.history-row').first().isVisible()) await page.getByTestId('shift-history').locator('summary').click()
  await page.locator('.history-row').click()
  await page.getByText('本人交班摘要 · 已存档', { exact: true }).waitFor()
  assert.equal(await page.getByTestId('shift-summary').textContent(), summary)
  await page.getByRole('button', { name: '开始当班', exact: true }).click()
  await page.getByTestId('pending-orders').getByText(f.orderNo, { exact: true }).waitFor()
  await page.getByText('本人当前班次 · 实时摘要', { exact: true }).waitFor()
  assert.ok(!(await page.getByTestId('shift-summary').textContent()).includes(f.shiftId + ' /'))
  await page.locator('.van-toast').waitFor({ state: 'hidden' })
  await page.screenshot({ path: join(f.output, 'staff-next-shift.png'), fullPage: true })
  // Real browser network outage, not an intercepted business response: failed reads clear old data.
  await context.setOffline(true)
  if (!await page.locator('.history-row').first().isVisible()) await page.getByTestId('shift-history').locator('summary').click()
  await page.locator('.history-row').click()
  await page.locator('.van-notice-bar').filter({ hasText: '网络异常' }).waitFor()
  assert.equal(await page.getByTestId('pending-orders').count(), 0)
  assert.equal(await page.getByTestId('shift-history').count(), 0)
  await context.setOffline(false)
  await page.getByRole('button', { name: '刷新工作台', exact: true }).click()
  await page.getByTestId('pending-orders').getByText(f.orderNo, { exact: true }).waitFor()
  // Change identity while a real confirmation is open: no old-page end command may be sent.
  let posted = 0
  page.on('request', request => { if (request.method() === 'POST' && /\/shift\/[^/]+\/end$/.test(new URL(request.url()).pathname)) posted++ })
  await page.getByRole('button', { name: '结束当班并生成汇总', exact: true }).click()
  await page.getByRole('button', { name: '确认', exact: true }).waitFor()
  await page.evaluate(() => {
    localStorage.setItem('h5_token', 'changed-local-fixture-identity')
    window.dispatchEvent(new StorageEvent('storage', { key: 'h5_token', newValue: 'changed-local-fixture-identity' }))
  })
  await page.getByRole('button', { name: '确认', exact: true }).click()
  await page.getByText(/登录身份已变化/).waitFor()
  await page.evaluate(() => new Promise(resolve => setTimeout(resolve, 0)))
  assert.equal(posted, 0)
  assert.equal(await page.getByTestId('pending-orders').count(), 0)
  assert.equal(await page.getByTestId('shift-history').count(), 0)
  assert.deepEqual(errors, [])
  await writeFile(join(f.output, 'passed.json'), JSON.stringify({ businessApis: 'REAL_LOCAL', channel: 'MOCK', browserOAuth: false, passed: true }))
  console.log('M5 real staff workspace browser acceptance PASS')
  await context.close()
} catch (error) {
  console.error(JSON.stringify({ networkFailures, path: page ? new URL(page.url()).pathname : null, notices: page ? await page.locator('.van-notice-bar').allTextContents() : [] }))
  await page?.screenshot({ path: join(f.output, 'failed.png'), fullPage: true }).catch(() => {})
  throw error
} finally { try { await browser?.close() } finally { await server?.close() } }
