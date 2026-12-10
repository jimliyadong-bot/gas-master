import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { createServer as netServer } from 'node:net'
import { createServer } from 'vite'
import { mkdtemp } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'

// Browser interactions against actual components; every business API is isolated below.
let server, browser, origin, shots
before(async () => {
  assert.ok(process.env.PLAYWRIGHT_MODULE, 'PLAYWRIGHT_MODULE must point to Playwright')
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
  const socket = netServer()
  await new Promise((resolve, reject) => { socket.once('error', reject); socket.listen(0, '127.0.0.1', resolve) })
  const port = socket.address().port
  await new Promise(resolve => socket.close(resolve))
  server = await createServer({ server: { host: '127.0.0.1', port, strictPort: true }, logLevel: 'error' })
  await server.listen(); origin = `http://127.0.0.1:${port}`
  browser = await chromium.launch({ headless: true })
  shots = await mkdtemp(join(tmpdir(), 'gas-staff-audit-'))
  console.log(`Screenshots: ${shots}`)
})
after(async () => { try { await browser?.close() } finally { await server?.close() } })
async function until(check) {
  const end = Date.now() + 8000
  while (Date.now() < end) { if (await check()) return; await new Promise(resolve => setTimeout(resolve, 20)) }
  assert.fail('fixture condition timed out')
}
const member = { memberPhone: '139****0001', stationName: '山西太原第一加油站', shiftId: 7, guns: [{ gunId: 1, gasType: 'CNG', gunNo: 1, unitPrice: '3.50', enabled: true }, { gunId: 2, gasType: 'LNG', gunNo: 2, enabled: false }] }
async function fixture(t) {
  const context = await browser.newContext({ viewport: { width: 390, height: 844 } })
  await context.addInitScript(() => {
    localStorage.setItem('h5_token', 'isolated-staff-audit')
    window.wx = { config() {}, ready(callback) { callback() }, error() {}, scanQRCode(callbacks) { window.__scanner = callbacks } }
  })
  const page = await context.newPage(); page.setDefaultTimeout(8000)
  const state = { errors: [], unexpected: [], posts: [], inspectCalls: 0, workCalls: 0, meCalls: 0, recordsFail: false, noGuns: false }
  const ok = (route, data) => route.fulfill({ json: { code: 0, data } })
  await context.route('**/api/**', route => {
    const url = new URL(route.request().url()), path = url.pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (path === '/api/h5/c/me') {
      state.meCalls++
      if (state.meFail) return route.fulfill({ json: { code: 500, msg: '身份读取失败' } })
      return ok(route, { memberId: 2, authVersion: 1, bindingId: 3, role: 'STAFF', phoneBound: true, phone: '139****0002', stationId: 1, stationName: member.stationName })
    }
    if (path === '/api/h5/wx/jssdk-config') return ok(route, { signature: 'fixture-sdk' })
    if (path === '/api/h5/s/proxy/inspect') {
      state.inspectCalls++
      if (state.inspectFail) return route.fulfill({ json: { code: 500, msg: '会员码已过期，请刷新' } })
      if (state.holdInspect) { state.inspectHeld = route; return }
      return ok(route, state.noGuns ? { ...member, guns: [] } : member)
    }
    if (path === '/api/h5/s/proxy/order') {
      state.posts.push(route.request().postDataJSON())
      if (state.holdSubmit) { state.submitHeld = route; return }
      if (state.submitFail) return route.abort('failed')
      return ok(route, { orderNo: 'FIXTURE-PROXY-1' })
    }
    if (path === '/api/h5/s/redeem/contexts') return state.recordsFail ? route.fulfill({ json: { code: 500, msg: 'fixture offline' } }) : ok(route, { rows: [], page: 1, hasMore: false })
    if (path === '/api/h5/s/workbench') {
      state.workCalls++
      if (state.workFail) return route.fulfill({ json: { code: 500, msg: '工作台暂不可用' } })
      return ok(route, { stationName: member.stationName, staffName: '张师傅', role: 'STAFF', myShift: true, activeShift: { shiftId: 7, staffName: '张师傅', startedAt: '2026-12-09 08:00:00' } })
    }
    if (path === '/api/h5/s/shifts/history') return ok(route, { rows: [{ shiftId: 6, staffName: '张师傅', startedAt: '2026-12-08 08:00:00', endedAt: '2026-12-08 18:00:00', redeemCount: 2 }], total: 1 })
    if (path === '/api/h5/s/orders/pending') return ok(route, { rows: [{ orderNo: 'FIXTURE-PENDING', status: url.searchParams.get('status'), gasType: 'CNG', gunNo: 1, estVolume: 100, createdAt: '2026-12-09 08:30:00' }], total: 1 })
    if (/\/api\/h5\/s\/shift\/\d+\/summary/.test(path)) return ok(route, { shiftId: path.includes('/6/') ? 6 : 7, active: !path.includes('/6/'), staffName: '张师傅', completedPayAmount: 350, redeemCount: 2, proxyCount: 1, cngVolume: 100, lngVolume: 0 })
    state.unexpected.push(`${route.request().method()} ${path}`)
    return route.abort()
  })
  page.on('pageerror', e => state.errors.push(e.message))
  t.after(async () => { await context.close(); assert.deepEqual(state.errors, []); assert.deepEqual(state.unexpected, []) })
  return { page, state }
}
async function proxyReady(page) {
  await page.goto(`${origin}/staff/proxy`)
  await page.getByRole('textbox', { name: '司机会员码' }).fill('a'.repeat(32))
  await page.getByRole('button', { name: '识别会员并选枪', exact: true }).click()
  await page.getByText(member.memberPhone, { exact: true }).waitFor()
}

test('proxy validates code/amount, renders no available guns, recovers from failed inspection', async t => {
  const { page, state } = await fixture(t)
  await page.goto(`${origin}/staff/proxy`)
  const input = page.getByRole('textbox', { name: '司机会员码' })
  await input.fill('z'.repeat(32)); await page.getByRole('button', { name: '识别会员并选枪', exact: true }).click()
  await page.getByText('请输入正确的32位会员码', { exact: true }).waitFor(); assert.equal(state.inspectCalls, 0)
  state.inspectFail = true
  await input.fill('a'.repeat(32)); await page.getByRole('button', { name: '识别会员并选枪', exact: true }).click()
  await page.locator('.van-notice-bar').getByText('会员码已过期，请刷新', { exact: true }).waitFor()
  state.inspectFail = false; state.noGuns = true
  await page.getByRole('button', { name: '识别会员并选枪', exact: true }).click()
  await page.getByText('暂无可用加气枪，请联系站点管理员设置当前价格。').waitFor()
  assert.ok(await page.getByRole('button', { name: '创建待司机确认订单' }).isDisabled())
  state.noGuns = false; await page.getByRole('button', { name: '识别会员并选枪', exact: true }).click()
  await page.getByRole('radio').first().waitFor()
  await page.getByPlaceholder('请输入金额').fill('0')
  await page.getByRole('button', { name: '创建待司机确认订单' }).click()
  await page.getByText('金额至少0.01元且最多两位小数', { exact: true }).waitFor(); assert.equal(state.posts.length, 0)
})

test('proxy freezes command while submitting, double click writes once; compact 320/390 form remains above navigation', async t => {
  const { page, state } = await fixture(t)
  await proxyReady(page); await page.getByPlaceholder('请输入金额').fill('100')
  await page.locator('.van-toast').waitFor({ state: 'hidden' })
  await page.locator('.van-overlay').waitFor({ state: 'hidden' })
  for (const width of [320, 390]) {
    await page.setViewportSize({ width, height: 844 })
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
    const submit = page.getByRole('button', { name: '创建待司机确认订单' })
    await submit.evaluate(el => el.scrollIntoView({ block: 'center' }))
    const box = await submit.boundingBox(), nav = await page.getByRole('navigation', { name: '主导航' }).boundingBox()
    assert.ok(box.y + box.height <= nav.y)
    await page.screenshot({ path: join(shots, `proxy-form-${width}.png`), fullPage: true })
  }
  state.holdSubmit = true
  await page.getByRole('button', { name: '创建待司机确认订单' }).evaluate(el => { el.click(); el.click() })
  await until(() => state.submitHeld)
  assert.equal(state.posts.length, 1)
  assert.ok(await page.getByRole('textbox', { name: '司机会员码' }).isDisabled())
  assert.ok(await page.getByPlaceholder('请输入金额').isDisabled())
  assert.ok(await page.getByRole('button', { name: '微信扫一扫' }).isDisabled())
  await state.submitHeld.fulfill({ json: { code: 0, data: { orderNo: 'FIXTURE-PROXY-1' } } })
  await page.getByText('订单 FIXTURE-PROXY-1 已创建，等待司机确认并付款').waitFor()
  assert.deepEqual(state.posts, [{ token: 'a'.repeat(32), shiftId: 7, gunId: 1, orderAmount: '100' }])
  await page.getByRole('button', { name: '返回工作台' }).click(); await page.waitForURL(`${origin}/staff`)
})

test('proxy network failure preserves inputs with result-check guidance; changing member clears old amount', async t => {
  const { page, state } = await fixture(t)
  await proxyReady(page); await page.getByPlaceholder('请输入金额').fill('100'); state.submitFail = true
  await page.getByRole('button', { name: '创建待司机确认订单' }).click()
  await page.locator('.van-notice-bar').getByText(/请先到工作台核对待司机确认订单/).waitFor()
  assert.equal(await page.getByPlaceholder('请输入金额').inputValue(), '100')
  assert.ok(await page.getByRole('button', { name: '创建待司机确认订单' }).isEnabled())
  await page.getByRole('textbox', { name: '司机会员码' }).fill('b'.repeat(32))
  await page.getByRole('button', { name: '识别会员并选枪', exact: true }).click()
  await page.getByPlaceholder('请输入金额').waitFor()
  assert.equal(await page.getByPlaceholder('请输入金额').inputValue(), '')
})

test('identity changes invalidate held proxy inspection and late native scan results', async t => {
  for (const source of ['inspect', 'scan', 'submit']) {
    const { page, state } = await fixture(t)
    await page.goto(`${origin}/staff/proxy`)
    if (source === 'submit') {
      await proxyReady(page); await page.getByPlaceholder('请输入金额').fill('100'); state.holdSubmit = true
      await page.getByRole('button', { name: '创建待司机确认订单' }).click()
      await until(() => state.submitHeld)
    } else if (source === 'inspect') {
      state.holdInspect = true
      await page.getByRole('textbox', { name: '司机会员码' }).fill('a'.repeat(32))
      await page.getByRole('button', { name: '识别会员并选枪', exact: true }).click()
      await until(() => state.inspectHeld)
    } else {
      await page.getByRole('button', { name: '微信扫一扫' }).click()
      await page.waitForFunction(() => !!window.__scanner)
      assert.ok(await page.getByRole('textbox', { name: '司机会员码' }).isDisabled())
    }
    await page.evaluate(() => { localStorage.setItem('h5_token', 'other-person'); window.dispatchEvent(new StorageEvent('storage', { key: 'h5_token', newValue: 'other-person' })) })
    await page.locator('.van-notice-bar').getByText(/登录身份已变化/).waitFor()
    if (source === 'inspect') await state.inspectHeld.fulfill({ json: { code: 0, data: member } })
    else if (source === 'submit') await state.submitHeld.fulfill({ json: { code: 0, data: { orderNo: 'LATE-OLD-IDENTITY-ORDER' } } })
    else await page.evaluate(() => window.__scanner.success({ resultStr: 'a'.repeat(32) }))
    assert.ok(await page.getByRole('button', { name: '微信扫一扫' }).isDisabled())
    assert.equal(await page.getByPlaceholder('请输入金额').count(), 0)
    assert.equal(await page.getByText(/LATE-OLD-IDENTITY-ORDER/).count(), 0)
    assert.equal(state.posts.length, source === 'submit' ? 1 : 0)
  }
})

test('redeem record failures have inline retry state and malformed codes have feedback', async t => {
  const { page, state } = await fixture(t); state.recordsFail = true
  await page.goto(`${origin}/staff/redeem`)
  await page.getByRole('alert').getByText('核验记录加载失败，请点击刷新重试').waitFor()
  state.recordsFail = false
  await page.getByRole('button', { name: '刷新本班记录' }).click()
  await page.getByText('本页暂无核验记录').waitFor()
  await page.getByRole('textbox', { name: '司机核销码' }).fill('z'.repeat(32))
  await page.getByRole('button', { name: '扫码核验订单', exact: true }).click()
  await page.getByText('请输入正确的32位核销码', { exact: true }).waitFor()
  await page.locator('.van-toast').waitFor({ state: 'hidden' })
  await page.locator('.van-overlay').waitFor({ state: 'hidden' })
  for (const width of [320, 390]) {
    await page.setViewportSize({ width, height: 844 })
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
    await page.screenshot({ path: join(shots, `redeem-${width}.png`), fullPage: true })
  }
})

test('work identity refresh error is visible and retry recovers; staff workbench filters/history/cancel/navigation work', async t => {
  const { page, state } = await fixture(t)
  await page.goto(`${origin}/staff/bind`)
  await until(() => state.meCalls >= 2)
  await page.getByRole('button', { name: '刷新身份', exact: true }).waitFor()
  state.meFail = true; await page.getByRole('button', { name: '刷新身份', exact: true }).click()
  await page.getByText('工作身份刷新失败，请重试；当前显示为上次获取的信息。', { exact: true }).waitFor()
  state.meFail = false; await page.getByRole('button', { name: '刷新身份', exact: true }).click()
  await until(async () => await page.locator('.van-notice-bar').count() === 0)
  await page.getByRole('button', { name: '进入员工工作台' }).click()
  await page.getByText('FIXTURE-PENDING', { exact: true }).waitFor()
  await page.getByLabel('订单状态').selectOption('WAIT_CONFIRM')
  await page.locator('.pending-row').getByText('待司机确认', { exact: true }).waitFor()
  await page.locator('[data-testid="shift-history"] > summary').click()
  await page.getByRole('button', { name: /班次 6/ }).click()
  await page.getByText('本人交班摘要 · 已存档').waitFor()
  await page.getByRole('button', { name: '结束当班并生成汇总' }).click()
  await page.getByRole('button', { name: '取消', exact: true }).click()
  await page.locator('.van-toast').waitFor({ state: 'hidden' })
  await page.locator('.van-overlay').waitFor({ state: 'hidden' })
  for (const width of [320, 390]) {
    await page.setViewportSize({ width, height: 844 })
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
    await page.screenshot({ path: join(shots, `workbench-${width}.png`), fullPage: true })
  }
  await page.getByRole('navigation', { name: '主导航' }).getByRole('link', { name: '首页' }).click()
  await page.getByText('本人当班', { exact: true }).waitFor()
  await page.getByRole('button', { name: '会员代下单' }).click(); await page.waitForURL(`${origin}/staff/proxy`)
})
