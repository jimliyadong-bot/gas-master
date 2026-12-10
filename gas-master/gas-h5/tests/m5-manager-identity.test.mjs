import assert from 'node:assert/strict'
import { test, before, after } from 'node:test'
import { pathToFileURL } from 'node:url'
import { mkdtemp } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { createServer } from 'vite'
import { createServer as netServer } from 'node:net'
const enabled = !!process.env.PLAYWRIGHT_MODULE
let server, browser, origin
before(async () => {
  if (!enabled) return
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
  const socket = netServer()
  await new Promise(resolve => socket.listen(0, '127.0.0.1', resolve))
  const port = socket.address().port
  await new Promise(resolve => socket.close(resolve))
  server = await createServer({ cacheDir: await mkdtemp(join(tmpdir(), 'gas-m5-manager-cache-')), server: { host: '127.0.0.1', port, strictPort: true }, logLevel: 'error' })
  await server.listen(); origin = 'http://127.0.0.1:' + server.httpServer.address().port
  browser = await chromium.launch({ headless: true })
})
after(async () => { try { await browser?.close() } finally { await server?.close() } })
for (const kind of ['overview-401', 'batches-success']) {
  test(`manager identity: held ${kind} cannot overwrite switched identity or repaint old data`, { skip: !enabled, timeout: 45000 }, async () => {
    const context = await browser.newContext()
    let held, hold = false, releaseStarted
    const started = new Promise(resolve => { releaseStarted = resolve })
    const overview = { stationId: 1, stationName: '旧身份站点', inventory: [{ poolId: 1, gasType: 'CNG', totalIn: 100, reserved: 10, consumed: 120, adjusted: 0, available: -30 }] }
    const batches = { total: 1, rows: [{ batchId: 1, batchNo: 'OWNED-A', gasType: 'CNG', qty: 100, receivedQty: 100, amount: 300 }] }
    const answer = (route, data) => route.fulfill({ contentType: 'application/json', body: JSON.stringify({ code: 0, data }) })
    try {
      await context.addInitScript(() => localStorage.setItem('h5_token', 'owned-A'))
      const page = await context.newPage(); page.setDefaultTimeout(15000)
      const unexpected = []
      await page.route('**/api/h5/**', async route => {
        const path = new URL(route.request().url()).pathname
        if (path === '/api/h5/c/me') return answer(route, { role: 'STATION_ADMIN', memberId: route.request().headers().authorization === 'Bearer owned-B' ? 22 : 21, authVersion: 1, bindingId: 31, phoneBound: true, stationId: 1 })
        if (!['/api/h5/m/overview', '/api/h5/m/batches'].includes(path)) { unexpected.push(path); return route.fulfill({ status: 500, body: '{}' }) }
        assert.equal(route.request().headers().authorization, 'Bearer owned-A')
        if (hold && path.endsWith(kind.startsWith('overview') ? '/overview' : '/batches')) { held = route; releaseStarted(); return }
        return answer(route, path.endsWith('/overview') ? overview : batches)
      })
      await page.goto(origin + '/manager'); await page.locator('.stock-card').waitFor(); await page.locator('.batch-card').waitFor()
      hold = true
      await page.locator('.filter-toggle').click()
      await page.getByRole('button', { name: '查询 / 刷新', exact: true }).click(); await started
      await page.evaluate(() => { localStorage.setItem('h5_token', 'owned-B'); window.dispatchEvent(new StorageEvent('storage', { key: 'h5_token', newValue: 'owned-B' })) })
      await page.waitForURL('**/index')
      const received = page.waitForResponse(r => r.url() === held.request().url())
      if (kind === 'overview-401') await held.fulfill({ status: 401, contentType: 'application/json', body: '{"msg":"expired"}' })
      else await answer(held, batches)
      await (await received).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      assert.equal(await page.evaluate(() => localStorage.getItem('h5_token')), 'owned-B')
      assert.equal(new URL(page.url()).pathname, '/index')
      assert.equal(await page.locator('.stock-card').count(), 0); assert.equal(await page.locator('.batch-card').count(), 0)
      assert.equal(await page.getByRole('button', { name: '新建采购批次', exact: true }).count(), 0)
      assert.equal(await page.getByText('旧身份站点', { exact: true }).count(), 0)
      assert.deepEqual(unexpected, [])
    } finally { await context.close() }
  })
}
