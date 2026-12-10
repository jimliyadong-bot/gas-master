import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { createServer } from 'vite'
import { mkdtemp } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'

let server, browser, origin, shots
before(async () => {
  assert.ok(process.env.PLAYWRIGHT_MODULE)
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
  server = await createServer({ server: { host: '127.0.0.1', port: 0, strictPort: false }, logLevel: 'error' })
  await server.listen()
  origin = `http://127.0.0.1:${server.httpServer.address().port}`
  browser = await chromium.launch({ headless: true })
  shots = await mkdtemp(join(tmpdir(), 'gas-staff-home-review-'))
  console.log(`Screenshots: ${shots}`)
})
after(async () => { try { await browser?.close() } finally { await server?.close() } })
const activeShift = { staffName: '张师傅', startedAt: '2026-12-09 08:00:00' }
async function fixture(t, phoneBound = true) {
  const context = await browser.newContext({ viewport: { width: 390, height: 844 } })
  t.after(() => context.close())
  await context.addInitScript(() => localStorage.setItem('h5_token', 'fixture-staff'))
  const page = await context.newPage()
  page.setDefaultTimeout(8000)
  const state = { calls: 0, errors: [], unexpected: [] }
  state.reply = route => route.fulfill({ json: { code: 0, data: { myShift: false, activeShift: null } } })
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (path === '/api/h5/c/me') return route.fulfill({ json: { code: 0, data: { memberId: 2, authVersion: 1, bindingId: 3, role: 'STAFF', stationId: 1, stationName: '山西太原第一加油站', phoneBound } } })
    if (path === '/api/h5/s/workbench') { state.calls++; return state.reply(route) }
    if (path === '/api/h5/s/redeem/contexts') return route.fulfill({ json: { code: 0, data: { rows: [], page: 1, hasMore: false } } })
    state.unexpected.push(`${route.request().method()} ${path}`)
    return route.abort()
  })
  page.on('pageerror', error => state.errors.push(error.message))
  t.after(() => { assert.deepEqual(state.errors, []); assert.deepEqual(state.unexpected, []) })
  return { page, state }
}

test('idle and other shifts keep shortcuts disabled; current shift enables real destinations', async t => {
  const { page, state } = await fixture(t)
  await page.goto(`${origin}/index`)
  await page.getByText('未开始当班', { exact: true }).waitFor()
  const redeem = page.getByRole('button', { name: '扫码核销' })
  const proxy = page.getByRole('button', { name: '会员代下单' })
  assert.ok(await redeem.isDisabled())
  assert.ok(await proxy.isDisabled())
  await page.screenshot({ path: join(shots, 'idle-390.png'), fullPage: true })
  state.reply = route => route.fulfill({ json: { code: 0, data: { myShift: false, activeShift } } })
  await page.getByRole('button', { name: '刷新当班状态' }).click()
  await page.getByText('他人当班', { exact: true }).waitFor()
  assert.ok(await redeem.isDisabled())
  state.reply = route => route.fulfill({ json: { code: 0, data: { myShift: true, activeShift } } })
  await page.getByRole('button', { name: '刷新当班状态' }).click()
  await page.getByText('本人当班', { exact: true }).waitFor()
  for (const width of [320, 390, 768]) {
    await page.setViewportSize({ width, height: 844 })
    await page.evaluate(() => document.fonts.ready)
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
    await page.screenshot({ path: join(shots, `active-${width}.png`), fullPage: true })
  }
  await redeem.click()
  await page.waitForURL(`${origin}/staff/redeem`)
  await page.getByPlaceholder('微信扫码或手动输入32位码').waitFor()
  await page.goto(`${origin}/index`)
  await page.getByText('本人当班', { exact: true }).waitFor()
  await proxy.click()
  await page.waitForURL(`${origin}/staff/proxy`)
  await page.getByPlaceholder('微信扫码或手动输入32位码').waitFor()
})

test('failed state is not reported as idle and refresh recovers', async t => {
  const { page, state } = await fixture(t)
  state.reply = route => route.fulfill({ json: { code: 500, msg: 'offline fixture' } })
  await page.goto(`${origin}/index`)
  await page.getByText('当班状态加载失败，请刷新重试', { exact: true }).waitFor()
  assert.equal(await page.getByText('未开始当班', { exact: true }).count(), 0)
  assert.ok(await page.getByRole('button', { name: '扫码核销' }).isDisabled())
  state.reply = route => route.fulfill({ json: { code: 0, data: { myShift: false, activeShift: null } } })
  await page.getByRole('button', { name: '刷新当班状态' }).click()
  await page.getByText('未开始当班', { exact: true }).waitFor()
  assert.equal(state.calls, 2)
})

test('unbound staff sees binding entry without reading work data', async t => {
  const { page, state } = await fixture(t, false)
  await page.goto(`${origin}/index`)
  await page.getByRole('button', { name: '验证手机号', exact: true }).click()
  await page.waitForURL(`${origin}/bind`)
  assert.equal(state.calls, 0)
})

test('late previous account shift cannot enable current account shortcuts', async t => {
  const { page, state } = await fixture(t)
  let held, signal
  const started = new Promise(resolve => { signal = resolve })
  state.reply = route => { held = route; signal() }
  await page.goto(`${origin}/index`)
  await started
  state.reply = route => route.fulfill({ json: { code: 0, data: { myShift: false, activeShift: null } } })
  await page.evaluate(async () => {
    const { useAuthStore } = await import('/src/stores/auth.js')
    const auth = useAuthStore()
    localStorage.setItem('h5_token', 'fixture-other')
    auth.$patch({ token: 'fixture-other', me: { ...auth.me, memberId: 3, bindingId: 4 } })
  })
  await page.getByText('未开始当班', { exact: true }).waitFor()
  await held.fulfill({ json: { code: 0, data: { myShift: true, activeShift } } })
  await page.waitForTimeout(150)
  assert.ok(await page.getByRole('button', { name: '扫码核销' }).isDisabled())
  assert.equal(await page.getByText('本人当班', { exact: true }).count(), 0)
})
