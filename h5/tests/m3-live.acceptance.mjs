import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { createServer as netServer } from 'node:net'
import { access, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { createServer } from 'vite'
import jsQR from 'jsqr'

// Credentials arrive only via stdin. Every business API is real; only the WeChat signing/scanner
// boundary is a local test adapter. This does NOT constitute WeChat device/channel acceptance.
let input = ''
for await (const chunk of process.stdin) input += chunk
const fixture = JSON.parse(input)
input = ''
const backend = new URL(fixture.backend)
assert.ok(backend.protocol === 'http:' && backend.hostname === '127.0.0.1', 'loopback backend required')
const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
let server, browser
const results = []
async function waitFor(check, message, timeout = 30000) {
  const end = Date.now() + timeout
  while (Date.now() < end) { if (await check()) return; await new Promise(resolve => setTimeout(resolve, 50)) }
  throw new Error(message)
}
async function qr(page) {
  await page.locator('.dynamic-qr img').waitFor()
  await page.waitForFunction(() => { const image = document.querySelector('.dynamic-qr img'); return image?.complete && image.naturalWidth > 0 })
  const bitmap = await page.locator('.dynamic-qr img').evaluate(image => {
    const canvas = document.createElement('canvas')
    canvas.width = image.naturalWidth; canvas.height = image.naturalHeight
    const drawing = canvas.getContext('2d'); drawing.drawImage(image, 0, 0)
    return { width: canvas.width, height: canvas.height, pixels: Array.from(drawing.getImageData(0, 0, canvas.width, canvas.height).data) }
  })
  const result = jsQR(new Uint8ClampedArray(bitmap.pixels), bitmap.width, bitmap.height)
  assert.ok(result && /^[0-9a-f]{32}$/.test(result.data), 'rendered image must decode to a real dynamic code')
  assert.equal(await page.locator('.token-code').count(), 0, 'raw token text is not the delivered QR')
  return result.data
}
async function layout(page) {
  await page.evaluate(() => document.fonts.ready)
  const bounds = await page.evaluate(() => ({ width: innerWidth, scroll: document.documentElement.scrollWidth, shell: document.querySelector('.app-shell').getBoundingClientRect().width }))
  assert.ok(bounds.scroll <= bounds.width + 1, 'no horizontal overflow')
  assert.ok(Math.abs(bounds.shell - Math.min(bounds.width, 390)) < 2, 'responsive app shell')
}
try {
  const socket = netServer()
  await new Promise((resolve, reject) => { socket.once('error', reject); socket.listen(0, '127.0.0.1', resolve) })
  const port = socket.address().port
  await new Promise(resolve => socket.close(resolve))
  server = await createServer({ server: { host: '127.0.0.1', port, strictPort: true, proxy: { '/api': { target: backend.origin, changeOrigin: true } } }, logLevel: 'error' })
  await server.listen()
  const origin = `http://127.0.0.1:${port}`
  browser = await chromium.launch({ headless: true })
  for (const [index, scenario] of fixture.scenarios.entries()) {
    const driverContext = await browser.newContext({ viewport: { width: 375, height: 900 } })
    const staffContext = await browser.newContext({ viewport: { width: 375, height: 900 } })
    const pageErrors = [], apiErrors = [], responseChecks = []
    let completionCalls = 0, realCompletionObserved = false
    const payloads = []
    await driverContext.addInitScript(token => localStorage.setItem('h5_token', token), scenario.memberJwt)
    await staffContext.addInitScript(token => {
      localStorage.setItem('h5_token', token)
      window.wx = { config() {}, ready(callback) { callback() }, error() {}, scanQRCode(options) { options.success({ resultStr: window.__m3DecodedScan }) } }
    }, scenario.staffJwt)
    await staffContext.route('**/*', async route => {
      const url = new URL(route.request().url())
      if (url.origin !== origin) return route.abort()
      if (url.pathname === '/api/h5/wx/jssdk-config') return route.fulfill({ json: { code: 0, data: { appId: 'local-scanner-test', timestamp: 1, nonceStr: 'local-test', signature: 'LOCAL_TEST_ADAPTER' } } })
      if (url.pathname === '/api/h5/s/redeem' && route.request().method() === 'POST') {
        completionCalls++
        payloads.push(route.request().postDataJSON())
        if (completionCalls === 1) {
          if (index === 0) {
            const response = await route.fetch(); const body = await response.json()
            assert.ok(body.code === 0, 'real completion must succeed before response is deliberately lost')
            realCompletionObserved = true
          }
          // Scenario 0 loses a COMMITTED response. Scenario 1 loses the request before the server receives it.
          return route.abort('failed')
        }
      }
      return route.continue()
    })
    const driver = await driverContext.newPage(), staff = await staffContext.newPage()
    driver.on('pageerror', error => pageErrors.push(error.message)); staff.on('pageerror', error => pageErrors.push(error.message))
    staff.on('response', response => {
      const path = new URL(response.url()).pathname
      if (path.startsWith('/api/h5/s/')) responseChecks.push(response.json().then(body => {
        if (body.code !== 0) apiErrors.push({ path, code: body.code })
      }).catch(() => apiErrors.push({ path, code: 'unreadable-response' })))
    })
    driver.setDefaultTimeout(15000); staff.setDefaultTimeout(15000)
    try {
      if (index === 0) {
        await driver.goto(`${origin}/member-token`)
        const old = await qr(driver), oldImage = await driver.locator('.dynamic-qr img').getAttribute('src')
        const refresh = driver.waitForResponse(response => { const url = new URL(response.url()); return url.pathname === '/api/h5/c/member/token' && url.searchParams.get('refresh') === 'true' })
        await driver.getByRole('button', { name: '刷新会员码', exact: true }).click()
        const refreshed = (await (await refresh).json()).data
        await driver.waitForFunction(previous => document.querySelector('.dynamic-qr img')?.src !== previous && !!document.querySelector('.dynamic-qr img'), oldImage)
        const memberCode = await qr(driver)
        assert.ok(memberCode !== old && memberCode === refreshed.token, 'manual member refresh must replace the QR')
        await layout(driver); await driver.screenshot({ path: join(fixture.output, 'member-qr-mobile.png'), fullPage: true })
        await driver.setViewportSize({ width: 960, height: 900 }); await layout(driver)
        await driver.screenshot({ path: join(fixture.output, 'member-qr-desktop.png'), fullPage: true })
        await driver.setViewportSize({ width: 375, height: 900 })
        await staff.goto(`${origin}/staff/proxy`)
        await staff.evaluate(value => { window.__m3DecodedScan = value }, memberCode)
        await staff.getByRole('button', { name: '微信扫一扫', exact: true }).click()
        await staff.getByText(scenario.stationName, { exact: true }).first().waitFor()
      }
      await driver.goto(`${origin}/order/${encodeURIComponent(scenario.orderNo)}`)
      const orderCode = await qr(driver)
      await layout(driver); await driver.screenshot({ path: join(fixture.output, `order-qr-${index}.png`), fullPage: true })
      await staff.goto(`${origin}/staff/redeem`)
      await staff.getByRole('button', { name: '微信扫一扫', exact: true }).waitFor()
      await waitFor(async () => await staff.getByRole('button', { name: '微信扫一扫', exact: true }).isEnabled(), 'initial recovery list did not finish')
      await staff.evaluate(value => { window.__m3DecodedScan = value }, orderCode)
      const inspection = staff.waitForResponse(response => new URL(response.url()).pathname === '/api/h5/s/redeem/inspect')
      await staff.getByRole('button', { name: '微信扫一扫', exact: true }).click()
      const initial = (await (await inspection).json()).data
      assert.ok(initial?.verificationId && initial.orderNo === scenario.orderNo, 'decoded QR must reach real inspection')
      await staff.getByPlaceholder('请输入实际加气量').waitFor()
      assert.equal(await staff.getByPlaceholder('请输入实际加气量').inputValue(), '', 'estimated quantity is not silently confirmed actual quantity')
      await layout(staff); await staff.screenshot({ path: join(fixture.output, `verified-${index}.png`), fullPage: true })
      await waitFor(async () => { try { await access(join(fixture.output, `original-code-expired-${index}`)); return true } catch { return false } }, 'parent did not apply owned short-code expiry')
      const recovery = staff.waitForResponse(response => new URL(response.url()).pathname === '/api/h5/s/redeem/context')
      await staff.reload()
      const restored = (await (await recovery).json()).data
      assert.ok(restored.verificationId === initial.verificationId && restored.expiresAtMillis === initial.expiresAtMillis, 'reload restores the same proof without renewal')
      await waitFor(async () => await staff.getByPlaceholder('请输入实际加气量').isEnabled(), 'recovered actual quantity field unavailable')
      await staff.getByPlaceholder('请输入实际加气量').fill('120.00')
      await staff.getByRole('button', { name: '在线完成核销', exact: true }).click()
      await staff.getByRole('button', { name: '确认', exact: true }).click()
      await waitFor(async () => completionCalls === 1 && (!index ? realCompletionObserved : true), 'first completion attempt missing')
      await staff.getByText('已有提交记录：保留原实际量，重试不会重复记账。也可查询服务器结果。', { exact: true }).waitFor()
      await waitFor(async () => !(await staff.getByRole('button', { name: '按原实际量重试完成', exact: true }).getAttribute('class')).includes('van-button--loading'), 'unknown response did not settle')
      await staff.screenshot({ path: join(fixture.output, `unknown-outcome-${index}.png`), fullPage: true })
      const finalRecovery = staff.waitForResponse(response => new URL(response.url()).pathname === '/api/h5/s/redeem/context')
      await staff.reload()
      const found = (await (await finalRecovery).json()).data
      assert.ok(found.verificationId === initial.verificationId, 'recovery must not switch verification')
      if (index === 0) {
        assert.equal(found.verificationStatus, 'COMPLETED')
        // Read-only receipt retry against the REAL backend after an already committed completion.
        const response = await staff.request.post(`${origin}/api/h5/s/redeem`, { headers: { Authorization: `Bearer ${scenario.staffJwt}`, Accept: 'application/json', 'X-Requested-With': 'XMLHttpRequest' }, data: payloads[0] })
        assert.ok((await response.json()).code === 0, 'real same-payload retry must return completion receipt')
      } else {
        assert.equal(found.verificationStatus, 'ACTIVE')
        const field = staff.getByPlaceholder('请输入实际加气量')
        assert.equal(await field.inputValue(), '120.00'); assert.equal(await field.isDisabled(), true)
        await waitFor(async () => await staff.getByRole('button', { name: '按原实际量重试完成', exact: true }).isEnabled(), 'retry remained disabled')
        await staff.getByRole('button', { name: '按原实际量重试完成', exact: true }).click()
        await staff.getByRole('button', { name: '确认', exact: true }).click()
        await waitFor(async () => completionCalls === 2, 'exact retry not sent')
        assert.ok(JSON.stringify(payloads[0]) === JSON.stringify(payloads[1]), 'retry payload must be byte-for-byte equivalent')
      }
      await staff.getByText('核销完成，实际量 120 m³ 已记账', { exact: true }).waitFor()
      assert.equal(await staff.evaluate(() => Object.keys(sessionStorage).filter(key => key.startsWith('gas:m3:attempt:')).length), 0, 'known completion clears its retry draft')
      // Losing the URL must not lose a committed receipt: the same employee's shift list can find it.
      await staff.goto(`${origin}/staff/redeem`)
      await staff.getByText(scenario.orderNo, { exact: true }).click()
      await staff.getByText('核销完成，实际量 120 m³ 已记账', { exact: true }).waitFor()
      await waitFor(async () => await staff.getByRole('button', { name: '微信扫一扫', exact: true }).isEnabled(), 'receipt recovery list did not finish')
      await layout(staff); await staff.screenshot({ path: join(fixture.output, `completed-${index}.png`), fullPage: true })
      await Promise.all(responseChecks)
      assert.deepEqual(apiErrors, []); assert.deepEqual(pageErrors, [])
      results.push({ qrDecoded: true, businessApisReal: true, scannerBoundary: 'LOCAL_TEST_ADAPTER_NOT_WECHAT_DEVICE', restoredWithoutRenewal: true, lostOutcome: index ? 'request-not-received' : 'response-after-commit', completed: true })
    } finally { await driverContext.close(); await staffContext.close() }
  }
  await writeFile(join(fixture.output, 'result.json'), JSON.stringify({ scenarios: results, wechatDevice: 'NOT_RUN' }, null, 2))
  console.log('M3 real-backend browser acceptance passed; WeChat device acceptance NOT_RUN')
} finally { try { await browser?.close() } finally { await server?.close() } }
