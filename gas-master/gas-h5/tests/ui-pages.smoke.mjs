import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { createServer as netServer } from 'node:net'
import { mkdtemp } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createServer } from 'vite'

// 15个实际Vue页面的响应式检查，所有API均拦截；不访问业务后端或数据库。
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
  shots = await mkdtemp(join(tmpdir(), 'gas-h5-ui-'))
  console.log(`H5 UI screenshots: ${shots}`)
})
after(async () => { try { await browser?.close() } finally { await server?.close() } })

const coupon = { couponId: 1, templateName: '加气立减券', buyerName: '测试能源采购商', faceValue: '20.00', thresholdAmount: '100.00', expireAt: '2026-12-31 23:59:59' }
const guns = [{ gunId: 1, gunNo: '01', gasType: 'CNG', unitPrice: '3.5800', enabled: true }, { gunId: 2, gunNo: '02', gasType: 'LNG', unitPrice: '4.2000', enabled: true }]
const order = { memberId: 71, orderNo: 'UI202611200001', stationName: '测试城北综合能源站', gasType: 'CNG', gunNo: '01', status: 'PAID', orderAmount: '300.00', payAmount: '280.00', discountAmount: '20.00', estVolume: '83.80', createTime: '2026-11-20 09:20:00', paidAt: '2026-11-20 09:21:00', memberPhone: '13800000001', shiftId: 7 }
const batch = { batchId: 1, batchNo: 'PB202611200001', stationName: '测试城北综合能源站', buyerName: '测试能源采购商', gasType: 'CNG', qty: '10000.00', receivedQty: '5800.00', unitPrice: '3.5800', amount: '35800.00', purchaseDate: '2026-11-20', remark: '本站采购，按实际到货分次入库' }
const inventory = [{ poolId: 1, gasType: 'CNG', available: '4200.00', totalIn: '5800.00', reserved: '300.00', consumed: '1300.00', adjusted: '0.00' }, { poolId: 2, gasType: 'LNG', available: '2300.00', totalIn: '3000.00', reserved: '100.00', consumed: '600.00', adjusted: '0.00' }]
async function fixture(width) {
  const context = await browser.newContext({ viewport: { width, height: 900 }, reducedMotion: 'reduce' })
  await context.addInitScript(() => localStorage.setItem('h5_token', 'ui-only-mock-token'))
  const state = { role: 'MEMBER', phoneBound: false, empty: false, orderStatus: 'PAID', workMode: 'mine', meError: false, meCalls: 0, errors: [], unexpected: [] }
  const page = await context.newPage()
  page.setDefaultTimeout(8000)
  page.on('pageerror', e => state.errors.push(e.message))
  page.on('console', message => { if (message.type() === 'warning' && /Failed to resolve component/.test(message.text())) state.errors.push(message.text()) })
  await context.route('**/api/**', async route => {
    const req = route.request(), url = new URL(req.url()), path = url.pathname
    if (!path.startsWith('/api/')) return route.continue()
    const ok = data => route.fulfill({ json: { code: 0, data } })
    if (path === '/api/h5/wx/jssdk-config') return ok({ signature: 'fixture', appId: 'fixture', timestamp: 1, nonceStr: 'fixture' })
    if (path === '/api/h5/c/me') {
      state.meCalls++
      return state.meError ? route.fulfill({ json: { code: 500, msg: '身份读取失败' } }) : ok({ role: state.role, phone: '138****0001', phoneBound: state.phoneBound, memberId: 71, authVersion: 1, bindingId: state.role === 'MEMBER' ? null : 8, stationId: state.role === 'MEMBER' ? null : 7, stationName: order.stationName })
    }
    if (path === '/api/h5/c/station/test-station') return ok({ stationId: 7, stationName: order.stationName, guns })
    if (path === '/api/h5/c/order/list') return route.fulfill({ json: { code: 0, rows: state.empty ? [] : ['PAID', 'WAIT_PAY', 'COMPLETED'].map((status, i) => ({ ...order, orderNo: `${order.orderNo}${i}`, status })) } })
    if (path === `/api/h5/c/order/${order.orderNo}`) return ok({ ...order, status: state.orderStatus })
    if (path === `/api/h5/c/order/${order.orderNo}/refund`) return ok({ orderNo: order.orderNo, orderStatus: state.orderStatus, latest: null, requested: null, canApply: state.orderStatus === 'PAID' })
    if (path === '/api/h5/c/member/token' || path.endsWith(`/${order.orderNo}/token`)) return ok({ token: 'a1b2c3d4'.repeat(4), remainSeconds: 60, refreshAfterSeconds: 30, expireAtMillis: Date.now() + 60_000 })
    if (path === '/api/h5/c/coupon/list' || path === '/api/h5/c/coupon/available') return ok(state.empty ? [] : [coupon])
    if (path === '/api/h5/c/order/preview') {
      const input = req.postDataJSON()
      return ok({ ...input, gasType: 'CNG', unitPrice: '3.5800', estVolume: '83.80', payAmount: input.orderAmount, discountAmount: '0.00', coupons: [coupon] })
    }
    if (path === '/api/h5/s/workbench') return ok({ stationName: order.stationName, staffName: '测试加气员', role: state.role, myShift: state.workMode === 'mine', activeShift: state.workMode === 'idle' ? null : { shiftId: 7, staffName: '测试加气员', startedAt: '2026-11-20 08:00:00', activeFlag: 1 } })
    if (path === '/api/h5/s/orders/pending') return ok({ rows: state.empty ? [] : [{ orderNo: order.orderNo, status: 'PAID', gunNo: 1, gasType: 'CNG', estVolume: '83.80', createdAt: order.createTime }], total: state.empty ? 0 : 1, page: 1, size: 20 })
    if (path === '/api/h5/s/shifts/history') return ok({ rows: [], total: 0, page: 1, size: 20 })
    if (path === '/api/h5/s/shift/7/summary') return ok({ shiftId: '7', stationId: '7', staffName: '测试加气员', stationName: order.stationName, active: true, startedAt: '2026-11-20 08:00:00', endedAt: null, proxyCount: 2, redeemCount: 1, cngVolume: '120.00', lngVolume: '0.00', completedPayAmount: '280.00' })
    if (path === '/api/h5/s/redeem/contexts') return ok({ rows: [], page: 1, hasMore: false })
    if (path === '/api/h5/s/redeem/inspect' || path === '/api/h5/s/redeem/context') return ok({ ...order, memberPhone: '138****0001', verificationId: 'c'.repeat(32), verificationStatus: 'ACTIVE', expiresAt: '2026-11-22 18:30:00', expiresAtMillis: Date.now() + 1_800_000 })
    if (path === '/api/h5/s/proxy/inspect') return ok({ stationName: order.stationName, memberPhone: '13800000001', shiftId: 7, guns })
    if (path === '/api/h5/m/overview') return ok({ stationName: order.stationName, buyerName: batch.buyerName, stationId: 7, inventory: state.empty ? [] : inventory })
    if (path === '/api/h5/m/batches') return ok({ rows: state.empty ? [] : [batch], total: state.empty ? 0 : 1 })
    if (path === '/api/h5/m/batches/1') return ok({ batch, inventory: inventory[0] })
    if (path === '/api/h5/m/batches/1/receipts') return ok({ rows: [{ receiptId: 1, qty: '5800.00', remain: '4200.00', receivedAt: '2026-11-20 10:00:00', createBy: '测试站管', remark: '实际到货' }], total: 1 })
    state.unexpected.push(`${req.method()} ${path}`)
    return route.fulfill({ status: 404, json: { code: 500, msg: 'UI测试未配置该API' } })
  })
  return { context, page, state }
}

async function checkLayout(page, width) {
  await page.waitForFunction(() => getComputedStyle(document.documentElement).getPropertyValue('--app-width').trim() === '390px')
  await page.evaluate(() => document.fonts.ready)
  const size = await page.evaluate(() => {
    const shell = document.querySelector('.app-shell').getBoundingClientRect()
    return { width: shell.width, left: shell.left, scrollWidth: document.documentElement.scrollWidth, viewport: innerWidth }
  })
  assert.ok(size.scrollWidth <= size.viewport + 1, `横向溢出: ${JSON.stringify(size)}`)
  assert.ok(Math.abs(size.width - Math.min(width, 390)) <= 2)
  assert.ok(Math.abs(size.left - (width - size.width) / 2) <= 2)
  const nav = page.getByRole('navigation', { name: '主导航' })
  await nav.waitFor()
  const box = await nav.boundingBox()
  assert.ok(box.x >= size.left && box.x + box.width <= size.left + size.width + 1)
  assert.equal(await nav.getByRole('link').count(), 3)
  assert.equal(await nav.locator('[aria-current="page"]').count(), 1)
  for (const link of await nav.getByRole('link').all()) {
    const rect = await link.boundingBox()
    assert.ok(rect.height >= 44 && rect.width >= 44)
    assert.equal(await link.locator('svg').count(), 1)
  }
  assert.ok(await page.locator('.app-page').evaluate(el => parseFloat(getComputedStyle(el).paddingBottom) >= 84), '内容需要为浮动导航留位')
}

const pages = [
  ['home', '/index', 'MEMBER'], ['mine', '/mine', 'MEMBER'],
  ['bind', '/bind', 'MEMBER'], ['staff-bind', '/staff/bind', 'MEMBER'],
  ['member-code', '/member-token', 'MEMBER'], ['coupons', '/coupons', 'MEMBER'],
  ['orders', '/orders', 'MEMBER'], ['order-detail', `/order/${order.orderNo}`, 'MEMBER'],
  ['station', '/station/test-station', 'MEMBER'], ['workbench', '/staff', 'STAFF'],
  ['proxy', '/staff/proxy', 'STAFF'], ['redeem', '/staff/redeem', 'STAFF'],
  ['manager', '/manager', 'STATION_ADMIN'], ['batch-create', '/manager/batches/new', 'STATION_ADMIN'],
  ['batch', '/manager/batches/1', 'STATION_ADMIN']
]
for (const width of [320, 390, 768, 1440]) {
  test(`all 15 H5 routes: content, navigation, no overflow at ${width}px`, { skip: !enabled, timeout: 120000 }, async () => {
    const { context, page, state } = await fixture(width)
    try {
      for (const [name, path, role] of pages) {
        state.role = role; state.phoneBound = name !== 'bind'
        await page.goto(`${origin}${path}`)
        await page.waitForURL(`${origin}${path}`)
        await page.locator('.app-page').waitFor()
        await page.waitForLoadState('networkidle')
        if (name === 'member-code' || name === 'order-detail') await page.locator('.dynamic-qr img').waitFor()
        assert.ok((await page.locator('.app-page').innerText()).trim().length > 10, `${name}: page has content`)
        await checkLayout(page, width)
        await page.screenshot({ path: join(shots, `${width}-${name}.png`), fullPage: true, animations: 'disabled' })
      }
      assert.deepEqual(state.errors, [])
      assert.deepEqual(state.unexpected, [])
    } finally { await context.close() }
  })
}

test('home service links, manual station entry, role navigation and selected parent tabs', { skip: !enabled }, async () => {
  const { context, page, state } = await fixture(390)
  try {
    state.phoneBound = true
    await page.goto(`${origin}/?station=test-station`)
    await page.waitForURL(`${origin}/station/test-station`)
    await page.getByText(order.stationName, { exact: true }).first().waitFor()
    state.phoneBound = false
    await page.goto(`${origin}/?station=test-station`)
    await page.waitForURL(`${origin}/bind?station=test-station`)
    state.phoneBound = true
    for (const [label, path] of [['会员码', '/member-token'], ['优惠券', '/coupons']]) {
      await page.goto(`${origin}/index`)
      await page.getByRole('button', { name: label, exact: true }).click()
      await page.waitForURL(`${origin}${path}`)
      assert.equal(await page.locator('.app-tabs [aria-current="page"]').getAttribute('href'), '/mine')
    }
    await page.goto(`${origin}/index`)
    await page.getByRole('button', { name: '扫码加气', exact: true }).click()
    await page.getByPlaceholder('请输入站点码（如站内二维码编号）').fill('http://example.test/?station=test-station')
    await page.getByRole('button', { name: '进入下单', exact: true }).click()
    await page.waitForURL(`${origin}/station/test-station`)
    assert.equal(await page.locator('.app-tabs [aria-current="page"]').getAttribute('href'), '/index')
    for (const [role, label, path] of [['MEMBER', '订单', '/orders'], ['STAFF', '工作台', '/staff'], ['STATION_ADMIN', '本站采购', '/manager']]) {
      state.role = role
      await page.goto(`${origin}/index`)
      await page.getByRole('navigation').getByRole('link', { name: label, exact: true }).click()
      await page.waitForURL(`${origin}${path}`)
      await page.getByRole('navigation').getByRole('link', { name: '我的', exact: true }).click()
      await page.waitForURL(`${origin}/mine`)
      await page.getByRole('navigation').getByRole('link', { name: '首页', exact: true }).click()
      await page.waitForURL(`${origin}/index`)
    }
    for (const [role, path, active] of [['MEMBER', `/order/${order.orderNo}`, '/orders'], ['STAFF', '/staff/proxy', '/staff'], ['STAFF', '/staff/redeem', '/staff'], ['STATION_ADMIN', '/manager/batches/1', '/manager']]) {
      state.role = role
      await page.goto(`${origin}${path}`)
      await page.locator(`.app-tabs a[href="${active}"][aria-current="page"]`).waitFor()
    }
    assert.deepEqual(state.errors, []); assert.deepEqual(state.unexpected, [])
  } finally { await context.close() }
})

test('initial identity failure has a retry; cross-tab identity changes refresh the same homepage', { skip: !enabled }, async () => {
  const { context, page, state } = await fixture(390)
  try {
    state.phoneBound = true; state.meError = true
    await page.goto(`${origin}/orders`)
    await page.waitForURL(`${origin}/index`)
    await page.getByText('身份信息加载失败', { exact: true }).waitFor()
    assert.equal(await page.getByRole('button', { name: '扫码加气', exact: true }).count(), 0)
    state.meError = false
    await page.getByRole('button', { name: '重新加载', exact: true }).click()
    await page.getByRole('button', { name: '扫码加气', exact: true }).waitFor()
    const other = await context.newPage()
    await other.goto(`${origin}/index`)
    await other.getByRole('button', { name: '扫码加气', exact: true }).waitFor()
    const beforeSwitch = state.meCalls
    await other.evaluate(() => { localStorage.setItem('h5_token', 'brief-B'); localStorage.setItem('h5_token', 'ui-only-mock-token') })
    await page.waitForFunction(() => !document.body.innerText.includes('正在读取身份信息'))
    await page.getByRole('button', { name: '扫码加气', exact: true }).waitFor()
    assert.ok(state.meCalls > beforeSwitch, 'A→B→A must reload the cleared profile')
    await page.getByRole('button', { name: '扫码加气', exact: true }).click()
    state.role = 'STAFF'
    await other.evaluate(() => localStorage.setItem('h5_token', 'changed-by-other-tab'))
    await page.getByRole('button', { name: '员工工作台', exact: true }).waitFor()
    assert.equal(await page.locator('.van-popup--bottom').isVisible(), false)
    assert.equal(await page.getByRole('button', { name: '扫码加气', exact: true }).count(), 0)
    await other.evaluate(() => localStorage.removeItem('h5_token'))
    await page.getByRole('button', { name: '微信授权登录', exact: true }).waitFor()
    assert.equal(await page.getByRole('navigation').count(), 0)
    assert.deepEqual(state.errors, []); assert.deepEqual(state.unexpected, [])
  } finally { await context.close() }
})

test('closing station scanner ignores its delayed result; new page navigation resets scroll', { skip: !enabled }, async () => {
  const { context, page, state } = await fixture(320)
  try {
    state.phoneBound = true
    await page.goto(`${origin}/index`)
    await page.evaluate(() => { window.wx = { config() {}, ready(fn) { fn() }, error() {}, scanQRCode(args) { window.finishScan = args.success } } })
    await page.getByRole('button', { name: '扫码加气', exact: true }).click()
    await page.getByRole('button', { name: '微信扫一扫站点码', exact: true }).click()
    await page.waitForFunction(() => !!window.finishScan)
    await page.locator('.van-popup__close-icon').click()
    await page.evaluate(() => window.finishScan({ resultStr: 'test-station' }))
    await page.waitForTimeout(100)
    assert.equal(new URL(page.url()).pathname, '/index')
    await page.setViewportSize({ width: 320, height: 400 })
    await page.evaluate(() => window.scrollTo(0, document.body.scrollHeight))
    assert.ok(await page.evaluate(() => scrollY > 0))
    await page.getByRole('navigation').getByRole('link', { name: '我的', exact: true }).click()
    await page.waitForURL(`${origin}/mine`)
    await page.waitForFunction(() => scrollY === 0)
    assert.deepEqual(state.errors, []); assert.deepEqual(state.unexpected, [])
  } finally { await context.close() }
})
