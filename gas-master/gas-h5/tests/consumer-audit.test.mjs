import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { createServer as netServer } from 'node:net'
import { mkdtemp } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createServer } from 'vite'

// All API requests are intercepted: no SMS, phone binding, order or payment reaches a backend.
const enabled = !!process.env.PLAYWRIGHT_MODULE
let server, browser, origin, shots
before(async () => {
  if (!enabled) return
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
  const socket = netServer()
  await new Promise((ok, bad) => { socket.once('error', bad); socket.listen(0, '127.0.0.1', ok) })
  const port = socket.address().port
  await new Promise(ok => socket.close(ok))
  server = await createServer({ server: { host: '127.0.0.1', port, strictPort: true }, logLevel: 'error' })
  await server.listen()
  origin = `http://127.0.0.1:${port}`
  browser = await chromium.launch({ headless: true })
  shots = await mkdtemp(join(tmpdir(), 'gas-consumer-audit-'))
  console.log(`Consumer screenshots: ${shots}`)
})
after(async () => { try { await browser?.close() } finally { await server?.close() } })
const order = { memberId: 71, orderNo: 'AUDIT001', stationName: '测试城北综合能源站', gasType: 'CNG', gunNo: '01', status: 'PAID', orderAmount: '300.00', payAmount: '280.00', discountAmount: '20.00', estVolume: '83.80', createTime: '2026-12-08 09:20:00', paidAt: '2026-12-08 09:21:00' }
const coupon = { couponId: 1, templateName: '加气立减券', buyerName: '测试能源采购商', faceValue: '20.00', thresholdAmount: '100.00', expireAt: '2026-12-31 23:59:59' }
const guns = [{ gunId: 1, gunNo: '01', gasType: 'CNG', unitPrice: '3.5800' }, { gunId: 2, gunNo: '02', gasType: 'LNG', unitPrice: null }]
const sleep = ms => new Promise(ok => setTimeout(ok, ms))
async function fixture(width = 390) {
  const context = await browser.newContext({ viewport: { width, height: 844 }, reducedMotion: 'reduce' })
  await context.addInitScript(() => localStorage.setItem('h5_token', 'fixture-consumer-only'))
  const page = await context.newPage()
  page.setDefaultTimeout(8000)
  const state = { bound: true, stationError: false, emptyStation: false, orderError: false, couponError: false, couponDelay: 0, emptyOrders: false, emptyCoupons: false, bindDelay: 0, stationDelay: 0, previewDelay: 0, calls: [], errors: [], unexpected: [] }
  page.on('pageerror', e => state.errors.push(e.message))
  await context.route('**/api/**', async route => {
    const request = route.request(), url = new URL(request.url()), path = url.pathname
    if (!path.startsWith('/api/')) return route.continue()
    state.calls.push({ method: request.method(), path, data: request.postDataJSON(), query: url.search })
    const ok = data => route.fulfill({ json: { code: 0, data, realPaymentAvailable: state.paymentAvailable !== false } })
    const fail = () => route.fulfill({ status: 503, json: { code: 500, msg: '测试网络异常' } })
    if (path === '/api/h5/c/me') return ok({ memberId: 71, role: 'MEMBER', phoneBound: state.bound, phone: '138****0071', authVersion: 1, bindingId: null })
    if (path.startsWith('/api/h5/c/station/')) {
      await sleep(state.stationDelay)
      return state.stationError ? fail() : ok({ stationName: path.endsWith('/other') ? '另一测试站' : order.stationName, guns: state.emptyStation ? [] : guns })
    }
    if (path === '/api/h5/c/order/list') return route.fulfill({ json: { code: 0, rows: state.emptyOrders ? [] : [order] } })
    if (path === '/api/h5/c/order/AUDIT001') return state.orderError ? fail() : ok({ ...order, status: state.orderStatus || 'PAID' })
    if (path === '/api/h5/c/coupon/available') return ok([])
    if (path === '/api/h5/c/order/AUDIT001/refund') return ok({ orderNo: order.orderNo, orderStatus: 'PAID', latest: null, requested: null, canApply: true })
    if (path === '/api/h5/c/member/token' || path.endsWith('/AUDIT001/token')) return state.tokenError ? fail() : ok({ token: 'a1b2c3d4'.repeat(4), remainSeconds: 60, refreshAfterSeconds: 30, expireAtMillis: Date.now() + 60000 })
    if (path === '/api/h5/c/coupon/list') {
      const status = url.searchParams.get('status'), delay = state.couponDelay
      await sleep(delay)
      return state.couponError ? fail() : ok(state.emptyCoupons ? [] : [{ ...coupon, templateName: `${status}加气立减券` }])
    }
    if (path === '/api/h5/c/order/preview') {
      const input = request.postDataJSON()
      await sleep(state.previewDelay)
      return ok({ ...input, gasType: 'CNG', unitPrice: '3.5800', estVolume: '83.80', payAmount: input.orderAmount, discountAmount: '0.00', coupons: [coupon] })
    }
    if (path === '/api/h5/sms/send-code') return ok({})
    if (path === '/api/h5/sms/bind-phone') { await sleep(state.bindDelay); state.bound = true; return route.fulfill({ json: { code: 0, token: 'fixture-new-bound-token' } }) }
    if (path === '/api/h5/c/order' && request.method() === 'POST') return state.createLost ? route.abort('failed') : ok({ orderNo: order.orderNo })
    if (path === '/api/h5/c/order/AUDIT001/pay') { await sleep(state.payDelay || 0); return ok(state.payUrl ? { payUrl: state.payUrl } : {}) }
    if (path === '/api/h5/c/order/AUDIT001/confirm') { await sleep(state.confirmDelay || 0); return ok({ ...order, status: 'WAIT_PAY' }) }
    if (path === '/api/h5/c/order/AUDIT001/reject') return ok({})
    state.unexpected.push(`${request.method()} ${path}`)
    return route.fulfill({ status: 404, json: { code: 500, msg: 'Unconfigured fixture API' } })
  })
  return { context, page, state }
}
async function layout(page, name) {
  await page.waitForFunction(() => getComputedStyle(document.documentElement).getPropertyValue('--app-width').trim() === '390px')
  await page.evaluate(() => document.fonts.ready)
  await page.waitForTimeout(220)
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), `${name}: horizontal overflow`)
  assert.equal(await page.locator('.app-tabs').isVisible(), true, `${name}: bottom navigation`)
  await page.screenshot({ path: join(shots, `${page.viewportSize().width}-${name}.png`), fullPage: true })
}
async function clean(context, state) {
  await context.close()
  assert.deepEqual(state.errors, [])
  assert.deepEqual(state.unexpected, [])
}
for (const width of [320, 390]) {
  test(`Consumer seven-page click and layout audit ${width}`, { skip: !enabled, timeout: 60000 }, async () => {
    const { context, page, state } = await fixture(width)
    try {
      await page.goto(`${origin}/mine`)
      await page.getByText('手机已验证', { exact: true }).waitFor()
      await layout(page, 'mine')
      await page.getByText('会员码', { exact: true }).click()
      await page.locator('.dynamic-qr img').waitFor()
      const before = state.calls.filter(c => c.path === '/api/h5/c/member/token').length
      await page.getByRole('button', { name: '刷新会员码', exact: true }).click()
      await page.locator('.dynamic-qr img').waitFor()
      assert.ok(state.calls.filter(c => c.path === '/api/h5/c/member/token').length > before)
      await layout(page, 'member-token')
      await page.locator('.app-tabs').getByText('订单', { exact: true }).click()
      await page.locator('.order-card').waitFor()
      await layout(page, 'orders')
      await page.locator('.order-card').click()
      await page.locator('.dynamic-qr img').waitFor()
      await page.locator('.order-details summary').click()
      await page.locator('.refund-panel summary').evaluate(el => el.scrollIntoView({ block: 'center' }))
      await page.locator('.refund-panel summary').click()
      await page.getByPlaceholder('请输入退款原因').fill('测试取消')
      await page.getByRole('button', { name: '申请退款', exact: true }).evaluate(el => el.scrollIntoView({ block: 'center' }))
      await page.getByRole('button', { name: '申请退款', exact: true }).click()
      await page.getByRole('button', { name: '取消', exact: true }).click()
      assert.equal(state.calls.filter(c => c.path.endsWith('/refund') && c.method === 'POST').length, 0)
      await layout(page, 'order-detail-expanded')
      await page.goto(`${origin}/coupons`)
      await page.getByText('UNUSED加气立减券').waitFor()
      await page.getByRole('tab', { name: '已使用' }).click()
      await page.getByText('USED加气立减券', { exact: true }).waitFor()
      await page.getByRole('tab', { name: '已过期' }).click()
      await page.getByText('EXPIRED加气立减券').waitFor()
      await layout(page, 'coupons')
      await page.goto(`${origin}/station/test-station`)
      await page.getByPlaceholder('请输入加气金额（元）').fill('300')
      await page.getByText('预计气量', { exact: true }).waitFor()
      await page.getByText('优惠券', { exact: true }).click()
      await page.getByText('加气立减券 ¥20.00', { exact: true }).click()
      await page.getByText('加气立减券 -¥20.00', { exact: true }).waitFor()
      await layout(page, 'station')
      state.bound = false
      await page.goto(`${origin}/bind`)
      await page.getByPlaceholder('请输入 11 位手机号').fill('13800000001')
      await page.getByRole('button', { name: '获取验证码', exact: true }).click()
      await page.getByPlaceholder('6 位验证码').fill('123456')
      await layout(page, 'bind')
    } finally { await clean(context, state) }
  })
}
test('Binding validates six digits, blocks repeated send, and does not change identity after leaving', { skip: !enabled, timeout: 30000 }, async () => {
  const { context, page, state } = await fixture(320)
  try {
    state.bound = false
    await page.goto(`${origin}/bind`)
    await page.getByPlaceholder('请输入 11 位手机号').fill('13800000001')
    await page.getByRole('button', { name: '获取验证码' }).click()
    assert.equal(await page.getByRole('button', { name: /后重发/ }).isDisabled(), true)
    await page.getByPlaceholder('6 位验证码').fill('12')
    await page.getByRole('button', { name: '验证并绑定' }).click()
    await page.getByText('请输入 6 位验证码', { exact: true }).waitFor()
    assert.equal(state.calls.filter(c => c.path.endsWith('/bind-phone')).length, 0)
    state.bindDelay = 700
    await page.getByPlaceholder('6 位验证码').fill('123456')
    await Promise.all([page.waitForRequest(req => req.url().endsWith('/bind-phone')), page.getByRole('button', { name: '验证并绑定' }).click()])
    await page.locator('.app-tabs').getByText('我的', { exact: true }).click()
    await page.waitForTimeout(900)
    assert.equal(await page.evaluate(() => localStorage.getItem('h5_token')), 'fixture-consumer-only')
    assert.ok(page.url().endsWith('/mine'))
  } finally { await clean(context, state) }
})
test('Station loading/error retry/empty, amount validation and identity invalidation', { skip: !enabled, timeout: 30000 }, async () => {
  const { context, page, state } = await fixture()
  try {
    state.stationDelay = 400; state.stationError = true
    await page.goto(`${origin}/station/test-station`)
    await page.getByText('正在加载站点…', { exact: true }).waitFor()
    await page.getByRole('button', { name: '重新加载' }).waitFor()
    state.stationError = false; state.emptyStation = true
    await page.getByRole('button', { name: '重新加载' }).click()
    await page.getByText('本站暂无可用加气枪', { exact: true }).waitFor()
    assert.equal(await page.getByRole('button', { name: '提交订单' }).count(), 0)
    state.emptyStation = false
    await page.getByRole('button', { name: '刷新站点' }).click()
    await page.getByPlaceholder('请输入加气金额（元）').fill('0')
    await page.getByText('请输入大于 0 的金额，最多两位小数', { exact: true }).waitFor()
    assert.equal(await page.getByRole('button', { name: '提交订单' }).isDisabled(), true)
    await page.getByPlaceholder('请输入加气金额（元）').fill('100')
    await page.getByText('预计气量', { exact: true }).waitFor()
    await page.evaluate(() => { localStorage.setItem('h5_token', 'changed-fixture-only'); dispatchEvent(new StorageEvent('storage', { key: 'h5_token', newValue: 'changed-fixture-only' })) })
    assert.equal(await page.getByRole('button', { name: '提交订单' }).isDisabled(), true)
    await layout(page, 'station-identity-changed')
  } finally { await clean(context, state) }
})
test('Order initial failure has retry; empty orders/coupons and coupon races recover', { skip: !enabled, timeout: 30000 }, async () => {
  const { context, page, state } = await fixture()
  try {
    state.orderError = true
    await page.goto(`${origin}/order/AUDIT001`)
    await page.getByText('订单加载失败，请重试', { exact: true }).waitFor()
    await layout(page, 'order-error')
    state.orderError = false
    await page.getByRole('button', { name: '重新加载', exact: true }).click()
    await page.locator('.dynamic-qr img').waitFor()
    state.emptyOrders = true
    await page.goto(`${origin}/orders`)
    await page.getByText('暂无订单', { exact: true }).waitFor()
    await page.getByRole('button', { name: '出示会员码', exact: true }).click()
    await page.locator('.dynamic-qr img').waitFor()
    state.couponError = true
    await page.goto(`${origin}/coupons`)
    await page.getByText('优惠券加载失败', { exact: true }).waitFor()
    state.couponError = false; state.emptyCoupons = true
    await page.getByRole('button', { name: '重新加载', exact: true }).click()
    await page.getByText('暂无此类优惠券', { exact: true }).waitFor()
    state.emptyCoupons = false; state.couponDelay = 500
    await page.getByRole('tab', { name: '已使用' }).click()
    await page.waitForTimeout(70)
    state.couponDelay = 0
    await page.getByRole('tab', { name: '已过期' }).click()
    await page.getByText('EXPIRED加气立减券').waitFor()
    await page.waitForTimeout(600)
    assert.equal(await page.getByText('USED加气立减券', { exact: true }).count(), 0)
  } finally { await clean(context, state) }
})
test('Station latest preview owns amount, changing station resets form, fixture-only create pays once', { skip: !enabled, timeout: 30000 }, async () => {
  const { context, page, state } = await fixture()
  try {
    await page.goto(`${origin}/station/test-station`)
    state.previewDelay = 800
    await Promise.all([page.waitForRequest(r => r.url().endsWith('/preview')), page.getByPlaceholder('请输入加气金额（元）').fill('100')])
    state.previewDelay = 0
    await page.getByPlaceholder('请输入加气金额（元）').fill('200')
    await page.getByText('¥200', { exact: true }).waitFor()
    await page.waitForTimeout(850)
    assert.equal(await page.getByText('¥100', { exact: true }).count(), 0)
    await page.evaluate(() => document.querySelector('#app').__vue_app__.config.globalProperties.$router.push('/station/other'))
    await page.locator('.van-nav-bar__title').filter({ hasText: '另一测试站' }).waitFor()
    assert.equal(await page.getByPlaceholder('请输入加气金额（元）').inputValue(), '')
    assert.equal(await page.getByRole('button', { name: '提交订单' }).isDisabled(), true)
    await page.getByPlaceholder('请输入加气金额（元）').fill('200')
    await page.getByText('¥200', { exact: true }).waitFor()
    await page.getByRole('button', { name: '提交订单' }).evaluate(el => el.scrollIntoView({ block: 'center' }))
    await page.getByRole('button', { name: '提交订单' }).click()
    await page.locator('.dynamic-qr img').waitFor()
    const created = state.calls.filter(c => c.path === '/api/h5/c/order' && c.method === 'POST')
    assert.equal(created.length, 1)
    assert.equal(created[0].data.orderAmount, '200')
    assert.ok(created[0].data.requestId)
    assert.equal(state.calls.filter(c => c.path.endsWith('/pay')).length, 1)
  } finally { await clean(context, state) }
})
test('Member QR failure remains refreshable, and binding response cannot replace a changed identity', { skip: !enabled, timeout: 30000 }, async () => {
  const { context, page, state } = await fixture()
  try {
    state.tokenError = true
    await page.goto(`${origin}/member-token`)
    await page.getByText('会员码暂不可用，请刷新', { exact: true }).waitFor()
    state.tokenError = false
    await page.getByRole('button', { name: '刷新会员码', exact: true }).click()
    await page.locator('.dynamic-qr img').waitFor()
    state.bound = false; state.bindDelay = 600
    await page.goto(`${origin}/bind`)
    await page.getByPlaceholder('请输入 11 位手机号').fill('13800000001')
    await page.getByPlaceholder('6 位验证码').fill('123456')
    await Promise.all([page.waitForRequest(r => r.url().endsWith('/bind-phone')), page.getByRole('button', { name: '验证并绑定' }).click()])
    await page.evaluate(() => { localStorage.setItem('h5_token', 'changed-fixture-only'); dispatchEvent(new StorageEvent('storage', { key: 'h5_token', newValue: 'changed-fixture-only' })) })
    await page.waitForTimeout(800)
    assert.equal(await page.evaluate(() => localStorage.getItem('h5_token')), 'changed-fixture-only')
    assert.ok(page.url().endsWith('/index'), 'cross-tab identity change returns to the home screen')
  } finally { await clean(context, state) }
})
test('Unknown create result survives reload with exactly the same request and coupon', { skip: !enabled, timeout: 30000 }, async () => {
  const { context, page, state } = await fixture()
  try {
    await page.goto(`${origin}/station/test-station`)
    await page.getByPlaceholder('请输入加气金额（元）').fill('300')
    await page.getByText('预计气量', { exact: true }).waitFor()
    await page.getByText('优惠券', { exact: true }).click()
    await page.getByText('加气立减券 ¥20.00', { exact: true }).click()
    await page.getByText('加气立减券 -¥20.00', { exact: true }).waitFor()
    state.createLost = true
    await page.getByRole('button', { name: '提交订单' }).evaluate(el => el.scrollIntoView({ block: 'center' }))
    await Promise.all([page.waitForRequest(r => new URL(r.url()).pathname === '/api/h5/c/order'), page.getByRole('button', { name: '提交订单' }).click()])
    await page.getByText('订单结果待确认', { exact: true }).waitFor()
    const first = state.calls.find(c => c.path === '/api/h5/c/order' && c.method === 'POST').data
    const previews = state.calls.filter(c => c.path.endsWith('/preview')).length
    assert.equal(first.couponId, 1)
    await page.reload()
    await page.getByRole('button', { name: '重试原订单' }).waitFor()
    assert.equal(state.calls.filter(c => c.path.endsWith('/preview')).length, previews)
    await layout(page, 'station-pending-recovery')
    state.createLost = false
    await page.getByRole('button', { name: '重试原订单' }).click()
    await page.locator('.dynamic-qr img').waitFor()
    const writes = state.calls.filter(c => c.path === '/api/h5/c/order' && c.method === 'POST')
    assert.equal(writes.length, 2)
    assert.deepEqual(writes[1].data, first)
    assert.equal(await page.evaluate(() => sessionStorage.getItem('gas:consumer-order:v1:71')), null)
  } finally { await clean(context, state) }
})
test('Leaving confirm, reject or payment prevents late dialog, write and redirect', { skip: !enabled, timeout: 30000 }, async () => {
  const { context, page, state } = await fixture()
  const leave = () => page.locator('.app-tabs').getByText('我的', { exact: true }).click()
  try {
    state.orderStatus = 'WAIT_PAY'; state.payDelay = 600; state.payUrl = '/fixture-cashier-must-not-open'
    await page.goto(`${origin}/order/AUDIT001`)
    await Promise.all([page.waitForRequest(r => r.url().endsWith('/pay')), page.getByRole('button', { name: '继续支付' }).click()])
    await leave()
    await page.waitForTimeout(800)
    assert.ok(page.url().endsWith('/mine'))
    state.orderStatus = 'WAIT_CONFIRM'; state.confirmDelay = 600
    await page.goto(`${origin}/order/AUDIT001`)
    await Promise.all([page.waitForRequest(r => r.url().endsWith('/confirm')), page.getByRole('button', { name: '确认订单并去支付' }).click()])
    await leave()
    await page.waitForTimeout(800)
    assert.equal(await page.locator('.van-dialog:visible').count(), 0)
    await page.goto(`${origin}/order/AUDIT001`)
    await page.getByRole('button', { name: '拒绝代下单' }).click()
    await page.locator('.van-dialog').waitFor()
    await page.evaluate(() => document.querySelector('#app').__vue_app__.config.globalProperties.$router.push('/mine'))
    await page.waitForTimeout(200)
    assert.equal(await page.locator('.van-dialog:visible').count(), 0)
    assert.equal(state.calls.filter(c => c.path.endsWith('/reject')).length, 0)
    assert.equal(state.calls.filter(c => c.path.endsWith('/pay')).length, 1)
  } finally { await clean(context, state) }
})
test('Phone binding returns to the scanned station with the replaced token', { skip: !enabled, timeout: 30000 }, async () => {
  const { context, page, state } = await fixture()
  try {
    state.bound = false
    await page.goto(`${origin}/bind?station=test-station`)
    await page.getByPlaceholder('请输入 11 位手机号').fill('13800000001')
    await page.getByPlaceholder('6 位验证码').fill('123456')
    await page.getByRole('button', { name: '验证并绑定' }).click()
    await page.getByPlaceholder('请输入加气金额（元）').waitFor()
    assert.ok(page.url().endsWith('/station/test-station'))
    assert.equal(await page.evaluate(() => localStorage.getItem('h5_token')), 'fixture-new-bound-token')
  } finally { await clean(context, state) }
})

test('offline payment channel preserves the order and never starts a payment or cashier redirect', { skip: !enabled, timeout: 30000 }, async () => {
  const { context, page, state } = await fixture()
  try {
    state.paymentAvailable = false
    state.orderStatus = 'WAIT_PAY'
    await page.goto(origin + '/station/owned')
    await page.locator('input').first().fill('30.00')
    await page.getByText('线上支付暂未开放，提交后订单将保持待支付。').waitFor()
    await page.getByRole('button', { name: '提交订单' }).click()
    await page.waitForURL('**/order/AUDIT001')
    await page.getByRole('button', { name: '刷新状态' }).waitFor()
    assert.equal(await page.getByRole('button', { name: '继续支付' }).count(), 0)
    const reads = () => state.calls.filter(call => call.path === '/api/h5/c/order/AUDIT001').length
    const initial = reads()
    await page.waitForTimeout(3300)
    assert.equal(reads(), initial)
    assert.equal(state.calls.filter(call => call.path.endsWith('/pay')).length, 0)
  } finally { await clean(context, state) }
})
