import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { join } from 'node:path'
import { writeFile } from 'node:fs/promises'
import { createServer } from 'vite'
import jsQR from 'jsqr'

// Owned credentials arrive on stdin only; no API interception, fake sessions or test HTTP callbacks.
// All business requests use the real test Boot/MySQL server. WeChat/payment/SMS remain local mock.
let input = ''
for await (const chunk of process.stdin) input += chunk
const f = JSON.parse(input); input = ''
const backend = new URL(f.backend)
assert.ok(backend.protocol === 'http:' && backend.hostname === '127.0.0.1')
const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
let browser, server
const contexts = []
const auditCounts = {}
const audited = login => { auditCounts[login] = (auditCounts[login] || 0) + 1 }
const ajax = { Accept: 'application/json', 'X-Requested-With': 'XMLHttpRequest' }
async function rejected(response) {
  const body = await response.json()
  assert.ok(Object.hasOwn(body, 'code') && String(body.code) !== '0', 'server must reject request')
}
async function logged(login, password) {
  const context = await browser.newContext(); contexts.push(context)
  const response = await context.request.post(f.backend + '/login', { headers: ajax, form: { username: login, password, rememberMe: 'false' } })
  assert.equal((await response.json()).code, 0, 'real Shiro fixture login')
  context.fixtureLogin = login; audited(login)
  return context
}
try {
  browser = await chromium.launch({ headless: true })
  if (f.mode === 'admin') {
    const denied = await logged(f.deniedLogin, f.deniedPassword)
    await rejected(await denied.request.get(f.backend + '/gas/refund/context', { headers: ajax }))
    const context = await logged(f.login, f.password)
    const page = await context.newPage(); page.setDefaultTimeout(15000)
    const errors = []; page.on('pageerror', () => errors.push('pageerror'))
    await page.goto(f.backend + '/gas/refund/page?orderNo=' + f.orderNo)
    await page.waitForFunction(() => document.querySelector('#refund-message')?.textContent.includes('仅允许查询'))
    assert.equal(await page.locator('#apply-refund').isDisabled(), true, 'no framework CSRF means read-only')
    // Actual homepage creates session.csrf_token. Never add this endpoint to a whitelist.
    await context.request.get(f.backend + '/index')
    await page.reload()
    await page.waitForFunction(() => !document.querySelector('#apply-refund').disabled)
    const csrf = await page.locator('meta[name="csrf-token"]').getAttribute('content')
    assert.ok(csrf && csrf.length > 0)
    const binding = (await (await context.request.get(f.backend + '/gas/refund/context', { headers: ajax })).json()).data
    const bound = { ...ajax, Origin: f.backend, 'X-Refund-Actor': binding.actorId, 'X-Refund-Context': binding.csrfToken }
    const data = { requestKey: 'f'.repeat(32), reason: '不得通过缺失安全令牌的请求' }
    const target = f.backend + '/gas/refund/order/' + f.orderNo
    await rejected(await context.request.post(target, { headers: bound, data }))
    await rejected(await context.request.post(target, { headers: { ...ajax, 'X-CSRF-Token': csrf }, data }))
    await rejected(await context.request.post(target, { headers: { ...bound, 'X-CSRF-Token': csrf, Origin: 'https://cross-origin.invalid' }, data }))
    await rejected(await context.request.get(f.backend + '/gas/refund/order/' + f.foreignOrderNo, { headers: bound }))
    await rejected(await context.request.post(f.backend + '/gas/refund/order/' + f.foreignOrderNo, { headers: { ...bound, 'X-CSRF-Token': csrf }, data }))
    await page.locator('#refund-reason').fill('本地后台真实页面全额退款')
    await page.locator('#apply-refund').click()
    await page.locator('#confirm-yes').click()
    await page.waitForFunction(() => document.querySelector('#refund-state')?.textContent.includes('退款处理中'))
    const key = await page.locator('#request-key').textContent()
    assert.ok(/^[0-9a-f]{32}$/.test(key), 'persisted command displayed')
    await page.reload()
    await page.waitForFunction(() => document.querySelector('#refund-state')?.textContent.includes('退款处理中'))
    assert.equal(await page.locator('#request-key').textContent(), key)
    assert.equal(await page.locator('#apply-refund').isDisabled(), true)
    await page.screenshot({ path: join(f.output, 'admin-processing.png'), fullPage: true })
    const again = await context.request.post(f.backend + '/login', { headers: ajax, form: { username: f.login, password: f.password, rememberMe: 'false' } })
    assert.equal((await again.json()).code, 0); audited(f.login)
    await rejected(await context.request.get(target, { headers: bound }))
    assert.deepEqual(errors, [])
  } else {
    assert.ok(['h5', 'redeem'].includes(f.mode))
    server = await createServer({ cacheDir: join(f.output, 'vite-cache'), server: { host: '127.0.0.1', port: 0, strictPort: false, proxy: { '/api': { target: f.backend, changeOrigin: true } } }, logLevel: 'error' })
    await server.listen()
    const origin = 'http://127.0.0.1:' + server.httpServer.address().port
    const context = await browser.newContext({ viewport: { width: 375, height: 900 } }); contexts.push(context)
    // Token obtained through actual OAuth/exchange + send-code/bind-phone HTTP by the parent.
    await context.addInitScript(token => localStorage.setItem('h5_token', token), f.token)
    const page = await context.newPage(); page.setDefaultTimeout(20000)
    const errors = []; page.on('pageerror', () => errors.push('pageerror'))
    await page.goto(origin + '/order/' + f.orderNo)
    if (f.mode === 'redeem') {
      await page.locator('.dynamic-qr img').waitFor()
      await page.waitForFunction(() => { const img = document.querySelector('.dynamic-qr img'); return img?.complete && img.naturalWidth > 0 })
      const bitmap = await page.locator('.dynamic-qr img').evaluate(img => {
        const canvas = document.createElement('canvas'); canvas.width = img.naturalWidth; canvas.height = img.naturalHeight
        const ctx = canvas.getContext('2d'); ctx.drawImage(img, 0, 0)
        return { width: canvas.width, height: canvas.height, pixels: Array.from(ctx.getImageData(0, 0, canvas.width, canvas.height).data) }
      })
      const decoded = jsQR(new Uint8ClampedArray(bitmap.pixels), bitmap.width, bitmap.height)
      assert.ok(decoded && /^[0-9a-f]{32}$/.test(decoded.data), 'actual QR image decodes')
      const staffContext = await browser.newContext({ viewport: { width: 375, height: 900 } }); contexts.push(staffContext)
      await staffContext.addInitScript(token => localStorage.setItem('h5_token', token), f.staffToken)
      const staff = await staffContext.newPage(); staff.setDefaultTimeout(20000)
      staff.on('pageerror', () => errors.push('pageerror'))
      await staff.goto(origin + '/staff/redeem')
      await staff.getByPlaceholder('微信扫码或手动输入32位码').fill(decoded.data)
      const inspected = staff.waitForResponse(response => new URL(response.url()).pathname === '/api/h5/s/redeem/inspect')
      await staff.getByRole('button', { name: '扫码核验订单', exact: true }).click()
      const proof = (await (await inspected).json()).data
      assert.ok(proof.verificationId && proof.orderNo === f.orderNo)
      await staff.getByPlaceholder('请输入实际加气量').waitFor()
      assert.equal(await staff.getByPlaceholder('请输入实际加气量').inputValue(), '')
      const recovering = staff.waitForResponse(response => new URL(response.url()).pathname === '/api/h5/s/redeem/context')
      await staff.reload()
      const recovered = (await (await recovering).json()).data
      assert.ok(recovered.verificationId === proof.verificationId && recovered.expiresAtMillis === proof.expiresAtMillis)
      await staff.getByPlaceholder('请输入实际加气量').fill('12')
      await staff.getByRole('button', { name: '在线完成核销', exact: true }).click()
      await staff.getByRole('button', { name: '确认', exact: true }).click()
      await staff.getByText('核销完成，实际量 12 m³ 已记账', { exact: true }).waitFor()
      await staff.reload()
      await staff.getByText('核销完成，实际量 12 m³ 已记账', { exact: true }).waitFor()
      await staff.screenshot({ path: join(f.output, 'staff-completed.png'), fullPage: true })
    } else {
    await page.locator('.refund-panel > summary').click()
    await page.getByPlaceholder('请输入退款原因').fill('本地H5真实页面全额退款')
    await page.locator('.refund-submit').click()
    await page.getByRole('button', { name: '确认', exact: true }).click()
    await page.getByText('退款处理中，请勿核销；受理或超时不代表资金已退', { exact: true }).waitFor()
    const saved = await page.evaluate(() => Object.entries(localStorage).filter(([key]) => key.startsWith('gas:m4:')))
    assert.equal(saved.length, 1)
    await page.reload()
    await page.getByText('退款处理中，请勿核销；受理或超时不代表资金已退', { exact: true }).waitFor()
    assert.deepEqual(await page.evaluate(() => Object.entries(localStorage).filter(([key]) => key.startsWith('gas:m4:'))), saved)
    assert.equal(await page.locator('.dynamic-qr img').count(), 0, 'refunding order must not display code')
    await page.screenshot({ path: join(f.output, 'h5-processing.png'), fullPage: true })
    }
    assert.deepEqual(errors, [])
  }
  await writeFile(join(f.output, 'passed.json'), JSON.stringify({ mode: f.mode, businessApis: 'REAL_LOCAL', channel: 'MOCK', passed: true }))
  console.log('M1-M4 real local browser acceptance PASS: ' + f.mode)
} finally {
  for (const context of contexts) {
    if (context.fixtureLogin) {
      await context.request.get(f.backend + '/logout')
      audited(context.fixtureLogin)
    }
    await context.close()
  }
  try { await browser?.close() } finally { await server?.close() }
  await writeFile(join(f.output, 'audit-counts.json'), JSON.stringify(auditCounts))
}
