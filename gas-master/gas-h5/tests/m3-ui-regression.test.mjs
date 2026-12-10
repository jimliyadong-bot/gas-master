import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { createServer as netServer } from 'node:net'
import { createServer } from 'vite'
import jsQR from 'jsqr'

// Real Vue/QR renderer, entirely intercepted business APIs: client races only, no DB/channel claims.
const enabled = !!process.env.PLAYWRIGHT_MODULE
let server, browser, origin
before(async () => {
  if (!enabled) return
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
  const socket = netServer()
  await new Promise((ok, bad) => { socket.once('error', bad); socket.listen(0, '127.0.0.1', ok) })
  const port = socket.address().port; await new Promise(ok => socket.close(ok))
  server = await createServer({ server: { host: '127.0.0.1', port, strictPort: true }, logLevel: 'error' })
  await server.listen(); origin = `http://127.0.0.1:${port}`; browser = await chromium.launch({ headless: true })
})
after(async () => { try { await browser?.close() } finally { await server?.close() } })
async function waitFor(check, message) {
  const end = Date.now() + 10000
  while (Date.now() < end) { if (await check()) return; await new Promise(ok => setTimeout(ok, 20)) }
  throw new Error(message)
}
async function decode(page) {
  await page.locator('.dynamic-qr img').waitFor()
  await page.waitForFunction(() => document.querySelector('.dynamic-qr img')?.naturalWidth > 0)
  const image = await page.locator('.dynamic-qr img').evaluate(image => {
    const canvas = document.createElement('canvas'); canvas.width = image.naturalWidth; canvas.height = image.naturalHeight
    const ctx = canvas.getContext('2d'); ctx.drawImage(image, 0, 0)
    return { width: canvas.width, height: canvas.height, pixels: Array.from(ctx.getImageData(0, 0, canvas.width, canvas.height).data) }
  })
  const decoded = jsQR(new Uint8ClampedArray(image.pixels), image.width, image.height)
  assert.ok(decoded, 'QR must decode'); return decoded.data
}
async function fixture(role = 'MEMBER', mutation = null, rehearsal = false) {
  const context = await browser.newContext({ viewport: { width: 375, height: 900 } })
  await context.addInitScript(() => localStorage.setItem('h5_token', 'm3-ui-fake-token'))
  const page = await context.newPage(); page.setDefaultTimeout(10000)
  const state = { now: Date.now(), issued: [], held: [], holdToken: false, failToken: false, expired: false, holdInspection: false, holdCompletion: false, posts: [], unexpected: [], errors: [], inspected: false }
  const order = { memberId: 71, orderNo: 'M3-UI-ORDER', stationName: '核验测试站', rehearsal, status: rehearsal ? 'DRILL_READY' : 'PAID', gasType: 'CNG', gunNo: 1, payAmount: 280, orderAmount: 280, estVolume: 80, memberPhone: '139****0001' }
  const proof = { ...order, verificationId: 'f'.repeat(32), shiftId: 7, verificationStatus: 'ACTIVE', expiresAtMillis: state.now + 1800000, expiresAt: '2026-11-22 18:00:00' }
  page.on('pageerror', error => state.errors.push(error.message))
  // Vite adds version queries after a component changes. Keep them in the fixture,
  // so a suffix-only route matcher cannot silently bypass instrumentation again.
  await context.route(/\/src\/router\/index\.js(?:\?.*)?$/, async route => {
    const response = await route.fetch(); const source = await response.text()
    const versioned = source.replace(/(\/src\/views\/(?:MemberToken|OrderDetail|StaffRedeem)\.vue)([^"']*)(?=["'])/g,
      (_, path, query) => `${path}${query}${query ? '&' : '?'}m3-fixture-version=1`)
    assert.notEqual(versioned, source, 'fixture must exercise versioned component URLs')
    await route.fulfill({ response, body: versioned })
  })
  // Observe completion of the actual async handlers, not merely transport fulfillment.
  // Wrappers live only in intercepted Vite responses; production files remain untouched.
  await context.route(/\/src\/views\/[^/?]+\.vue(?:\?.*)?$/, async route => {
    const url = new URL(route.request().url()), path = url.pathname
    // Vue's style/template subrequests share the .vue pathname, but are not setup modules.
    if (url.searchParams.has('vue') || url.searchParams.has('type')) return route.continue()
    const names = path.endsWith('/MemberToken.vue') ? ['refresh'] : path.endsWith('/OrderDetail.vue') ? ['loadOrder', 'refreshToken'] : path.endsWith('/StaffRedeem.vue') ? ['inspect', 'submit', 'recover'] : []
    if (!names.length) return route.continue()
    const response = await route.fetch(); let source = await response.text()
    source = source.replace(/(\/src\/components\/DynamicQr\.vue)([^"']*)(?=["'])/g,
      (_, path, query) => `${path}${query}${query ? '&' : '?'}m3-fixture-version=1`)
    const vueImport = source.match(/from\s+["']([^"']*\/vue\.js[^"']*)["']/)
    assert.ok(vueImport, 'use the exact Vue module imported by the component')
    source = `import { nextTick as __m3NextTick } from ${JSON.stringify(vueImport[1])};\n` + source
    if (mutation === 'order-guard' && path.endsWith('/OrderDetail.vue')) {
      const guard = /if\s*\(unmounted\s*\|\|\s*sequence\s*!==\s*orderRequestSequence\s*\|\|\s*!order\.value\)\s*return\s*;?/
      assert.ok(guard.test(source), 'negative control must remove the exact post-await guard')
      // M4 added a guard after refund inspection; mutate the last one, after await refreshToken.
      const matches = [...source.matchAll(new RegExp(guard.source, 'g'))]
      const target = matches[matches.length - 1]
      source = source.slice(0, target.index) + source.slice(target.index + target[0].length)
    }
    for (const name of names) {
      const declaration = `async function ${name}(`
      assert.equal(source.split(declaration).length, 2, `instrument exactly one ${name}`)
      source = source.replace(declaration, `async function ${name}(...args) {
        try { return await __m3_original_${name}(...args) }
        catch (error) { (window.__m3HandlerErrors ??= []).push({ handler: '${name}', message: error.message }); throw error }
        finally {
          await __m3NextTick(); await __m3NextTick()
          window.__m3Handled ??= {}; window.__m3Handled['${name}'] = (window.__m3Handled['${name}'] || 0) + 1
        }
      }
      async function __m3_original_${name}(`)
    }
    await route.fulfill({ response, body: source })
  })
  if (mutation === 'expiry-guard') await context.route(/\/src\/components\/DynamicQr\.vue(?:\?.*)?$/, async route => {
    const url = new URL(route.request().url())
    if (url.searchParams.has('vue') || url.searchParams.has('type')) return route.continue()
    const response = await route.fetch(); const source = await response.text()
    const guard = /Number\.isFinite\(props\.expiresAt\)\s*&&\s*props\.expiresAt\s*>\s*now\.value/
    assert.ok(guard.test(source), 'negative control must remove the real expiry guard')
    await route.fulfill({ response, body: source.replace(guard, 'true') })
  })
  await context.route('**/api/**', async route => {
    const url = new URL(route.request().url()), path = url.pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (path === '/api/h5/c/order/list') return route.fulfill({ json: { code: 0, rows: [] } })
    const ok = data => route.fulfill({ json: { code: 0, data } })
    if (path === '/api/h5/c/me') return ok({ role, memberId: 71, userId: 21, stationId: role === 'MEMBER' ? null : 7, phoneBound: true })
    if (path === '/api/h5/s/workbench') return ok({ myShift: false, activeShift: null })
    if (path === '/api/h5/c/order/M3-UI-ORDER') return ok(order)
    if (path === '/api/h5/c/order/M3-UI-ORDER/refund') return ok({ orderNo: order.orderNo, orderStatus: order.status, latest: null, requested: null, canApply: order.status === 'PAID' })
    if (path === '/api/h5/c/member/token' || path === '/api/h5/c/order/M3-UI-ORDER/token') {
      const payload = { token: (state.issued.length + 1).toString(16).padStart(32, '0'), remainSeconds: 60, refreshAfterSeconds: 30, expireAtMillis: state.now + (state.expired ? -1 : 60000) }
      state.issued.push({ payload, refresh: url.searchParams.get('refresh') })
      if (state.holdToken) { state.held.push({ route, payload }); return }
      if (state.failToken) return route.fulfill({ json: { code: 500, msg: '测试刷新失败' } })
      return ok(payload)
    }
    if (path === '/api/h5/s/redeem/contexts') return ok({ rows: [], page: 1, hasMore: false })
    if (path === '/api/h5/s/redeem/context') return ok(state.inspected ? proof : null)
    if (path === '/api/h5/s/redeem/inspect') {
      state.inspected = true
      if (state.holdInspection) { state.held.push({ route, payload: proof }); return }
      return ok(proof)
    }
    if (path === '/api/h5/s/redeem') {
      state.posts.push(route.request().postDataJSON())
      if (state.holdCompletion) { state.held.push({ route, payload: { ...order, status: 'COMPLETED', actualVolume: 120 } }); return }
      return ok({ ...order, status: rehearsal ? 'DRILL_DONE' : 'COMPLETED', actualVolume: rehearsal ? 0 : 120 })
    }
    state.unexpected.push(path); return route.fulfill({ json: { code: 500, msg: 'unexpected test API' } })
  })
  return { context, page, state, proof, close: async () => { const handlerErrors = await page.evaluate(() => window.__m3HandlerErrors || []); await context.close(); assert.deepEqual(handlerErrors, []); assert.deepEqual(state.errors, []); assert.deepEqual(state.unexpected, []) } }
}
async function handled(page, name) {
  await page.waitForFunction(name => window.__m3Handled?.[name] >= 1, name)
}
async function staffReady(f) {
  await f.page.goto(`${origin}/staff/redeem`)
  await waitFor(async () => await f.page.getByPlaceholder('微信扫码或手动输入32位码').isEnabled(), 'initial list not ready')
  await f.page.getByPlaceholder('微信扫码或手动输入32位码').fill('a'.repeat(32))
  await f.page.getByRole('button', { name: '扫码核验订单', exact: true }).click()
  if (!f.state.holdInspection) await waitFor(async () => await f.page.getByPlaceholder('请输入实际加气量').isEnabled(), 'inspection not ready')
}
test('演练订单出示动态码，当班员工以零实际量提交', { skip: !enabled }, async () => {
  const member = await fixture('MEMBER', null, true)
  try {
    await member.page.goto(origin + '/order/M3-UI-ORDER')
    assert.equal(await decode(member.page), member.state.issued[0].payload.token)
    assert.equal(await member.page.locator('.refund-panel').count(), 0)
  } finally { await member.close() }

  const staff = await fixture('STAFF', null, true)
  try {
    await staff.page.goto(origin + '/staff/redeem')
    await staff.page.getByPlaceholder('微信扫码或手动输入32位码').fill('a'.repeat(32))
    await staff.page.getByRole('button', { name: '扫码核验订单', exact: true }).click()
    await staff.page.getByRole('button', { name: '完成演练核销' }).click()
    await staff.page.locator('.van-dialog__confirm').click()
    await staff.page.getByText('演练核销完成，无实际加气').waitFor()
    assert.equal(Number(staff.state.posts[0].actualVolume), 0)
    assert.equal(await staff.page.getByPlaceholder('请输入实际加气量').count(), 0)
  } finally { await staff.close() }
})

async function changeIdentity(page) {
  await page.evaluate(() => { localStorage.setItem('h5_token', 'm3-ui-another-fake-token'); window.dispatchEvent(new StorageEvent('storage', { key: 'h5_token', newValue: 'm3-ui-another-fake-token' })) })
  await page.getByText(/身份.*变化/).first().waitFor()
}
for (const kind of ['member', 'order']) test(`${kind} QR decodes, auto-refreshes at 30s, manual refresh forces new code, failed refresh clears image`, { skip: !enabled }, async () => {
  const f = await fixture()
  try {
    await f.page.clock.install({ time: new Date(f.state.now) })
    await f.page.goto(`${origin}/${kind === 'member' ? 'member-token' : 'order/M3-UI-ORDER'}`)
    const initial = await decode(f.page); assert.equal(initial, f.state.issued[0].payload.token)
    f.state.holdToken = true
    f.state.now += 30000; await f.page.clock.runFor(30001)
    await waitFor(() => f.state.held.length === 1, '30-second refresh missing')
    assert.equal(await f.page.locator('.dynamic-qr img').count(), 0, 'old QR must disappear while the replacement response is delayed')
    f.state.holdToken = false
    await f.state.held[0].route.fulfill({ json: { code: 0, data: f.state.held[0].payload } })
    await waitFor(async () => await decode(f.page) !== initial, 'replacement QR missing')
    const auto = await decode(f.page)
    await f.page.getByRole('button', { name: kind === 'member' ? '刷新会员码' : '刷新核销码', exact: true }).click()
    await waitFor(async () => f.state.issued.some(item => item.refresh === 'true') && await decode(f.page) !== auto, 'manual refresh did not replace QR')
    f.state.failToken = true; f.state.now += 61000; await f.page.clock.runFor(61001)
    await waitFor(async () => await f.page.locator('.dynamic-qr img').count() === 0, 'expired/failed QR remained visible')
  } finally { await f.close() }
})
test('delayed older PNG cannot replace a newer QR; renderer failure clears the old PNG', { skip: !enabled }, async () => {
  const f = await fixture()
  try {
    await f.page.goto(`${origin}/member-token`); await decode(f.page)
    await f.page.evaluate(async () => {
      const entry = performance.getEntriesByType('resource').find(item => item.name.includes('/qrcode.js?'))
      if (!entry) throw new Error('real QR module resource missing')
      const module = await import(entry.name), qr = module.default, original = qr.toDataURL
      window.__qrPending = []
      qr.toDataURL = (...args) => new Promise((resolve, reject) => window.__qrPending.push({ finish: async () => resolve(await original(...args)), fail: () => reject(new Error('fixture render failure')) }))
    })
    const refresh = f.page.getByRole('button', { name: '刷新会员码', exact: true })
    await refresh.click(); await f.page.waitForFunction(() => window.__qrPending.length === 1)
    assert.equal(await f.page.locator('.dynamic-qr img').count(), 0)
    await refresh.click(); await f.page.waitForFunction(() => window.__qrPending.length === 2)
    await f.page.evaluate(async () => window.__qrPending[1].finish()); const newest = await decode(f.page)
    await f.page.evaluate(async () => window.__qrPending[0].finish()); assert.equal(await decode(f.page), newest)
    await refresh.click(); await f.page.waitForFunction(() => window.__qrPending.length === 3)
    await f.page.evaluate(() => window.__qrPending[2].fail())
    await f.page.getByText('二维码生成失败，请刷新', { exact: true }).waitFor(); assert.equal(await f.page.locator('.dynamic-qr img').count(), 0)
  } finally { await f.close() }
})
for (const kind of ['member', 'order']) test(`${kind} identity switch discards an in-flight token response`, { skip: !enabled }, async () => {
  const f = await fixture(); f.state.holdToken = true
  try {
    await f.page.goto(`${origin}/${kind === 'member' ? 'member-token' : 'order/M3-UI-ORDER'}`)
    await waitFor(() => f.state.held.length === 1, 'token request not held')
    await changeIdentity(f.page)
    await f.state.held[0].route.fulfill({ json: { code: 0, data: f.state.held[0].payload } })
    await handled(f.page, kind === 'member' ? 'refresh' : 'loadOrder')
    assert.equal(await f.page.locator('.dynamic-qr img').count(), 0)
  } finally { await f.close() }
})
test('negative control: removing post-await order guard is detected after handler completion', { skip: !enabled }, async () => {
  const f = await fixture('MEMBER', 'order-guard'); f.state.holdToken = true
  try {
    await f.page.goto(`${origin}/order/M3-UI-ORDER`)
    await waitFor(() => f.state.held.length === 1, 'negative-control request not held')
    await changeIdentity(f.page)
    await f.state.held[0].route.fulfill({ json: { code: 0, data: f.state.held[0].payload } })
    await handled(f.page, 'loadOrder')
    const errors = await f.page.evaluate(() => window.__m3HandlerErrors || [])
    assert.ok(errors.some(error => error.handler === 'loadOrder' && /null.*status/.test(error.message)), 'barrier must detect the intentionally reintroduced null dereference')
    assert.deepEqual(f.state.unexpected, [])
  } finally { await f.context.close() }
})
test('expired token response never produces a QR image', { skip: !enabled }, async () => {
  const f = await fixture(); f.state.expired = true
  try { await f.page.goto(`${origin}/member-token`); await handled(f.page, 'refresh'); await f.page.getByText('二维码已失效，请刷新', { exact: true }).waitFor(); assert.equal(await f.page.locator('.dynamic-qr img').count(), 0) }
  finally { await f.close() }
})
test('negative control: removing QR expiry guard exposes the consumed expired response', { skip: !enabled }, async () => {
  const f = await fixture('MEMBER', 'expiry-guard'); f.state.expired = true
  try {
    await f.page.goto(`${origin}/member-token`); await handled(f.page, 'refresh')
    assert.equal(await decode(f.page), f.state.issued[0].payload.token, 'intentional mutant must exhibit the forbidden expired image')
  } finally { await f.close() }
})
test('staff identity switch rejects a late inspection response', { skip: !enabled }, async () => {
  const f = await fixture('STAFF'); f.state.holdInspection = true
  try {
    await staffReady(f); await waitFor(() => f.state.held.length === 1, 'inspection not held'); await changeIdentity(f.page)
    await f.state.held[0].route.fulfill({ json: { code: 0, data: f.proof } })
    await handled(f.page, 'inspect')
    assert.equal(await f.page.getByPlaceholder('请输入实际加气量').count(), 0); assert.equal(f.state.posts.length, 0)
  } finally { await f.close() }
})
test('confirmation cancel does not submit; double click is bounded; identity change hides late completion', { skip: !enabled }, async () => {
  const f = await fixture('STAFF'); f.state.holdCompletion = true
  try {
    await staffReady(f); assert.equal(await f.page.getByPlaceholder('请输入实际加气量').inputValue(), '')
    await f.page.getByPlaceholder('请输入实际加气量').fill('120.00')
    const submit = f.page.getByRole('button', { name: '在线完成核销', exact: true })
    const submitElement = await submit.elementHandle()
    await submit.click(); await submitElement.dispatchEvent('click'); assert.equal(await f.page.locator('.van-dialog').count(), 1)
    await f.page.getByRole('button', { name: '取消', exact: true }).click(); assert.equal(f.state.posts.length, 0)
    await waitFor(async () => await submit.isEnabled(), 'cancel did not unlock form')
    await submit.click(); await f.page.getByRole('button', { name: '确认', exact: true }).click()
    await waitFor(() => f.state.posts.length === 1, 'completion not sent')
    await submitElement.dispatchEvent('click'); assert.equal(f.state.posts.length, 1)
    const finishedBefore = await f.page.evaluate(() => window.__m3Handled?.submit || 0)
    await changeIdentity(f.page); await f.state.held[0].route.fulfill({ json: { code: 0, data: f.state.held[0].payload } })
    await f.page.waitForFunction(count => window.__m3Handled?.submit > count, finishedBefore)
    assert.equal(await f.page.getByText(/核销完成，实际量/).count(), 0)
  } finally { await f.close() }
})
test('corrupt retry storage fails closed without overwriting the record', { skip: !enabled }, async () => {
  const f = await fixture('STAFF'); const key = `gas:m3:attempt:${f.proof.verificationId}`
  try {
    await f.context.addInitScript(key => sessionStorage.setItem(key, '{broken'), key)
    await staffReady(f).catch(async error => { if (!await f.page.getByText(/重试记录.*损坏/).count()) throw error })
    await f.page.getByText(/重试记录.*损坏/).first().waitFor()
    assert.equal(await f.page.getByRole('button', { name: '在线完成核销', exact: true }).isDisabled(), true)
    assert.equal(await f.page.evaluate(key => sessionStorage.getItem(key), key), '{broken'); assert.equal(f.state.posts.length, 0)
  } finally { await f.close() }
})
test('unwritable retry storage prevents sending a completion', { skip: !enabled }, async () => {
  const f = await fixture('STAFF')
  try {
    await staffReady(f); await f.page.getByPlaceholder('请输入实际加气量').fill('120.00')
    await f.page.evaluate(() => { const original = Storage.prototype.setItem; Storage.prototype.setItem = function (key, value) { if (key.startsWith('gas:m3:attempt:')) throw new Error('quota fixture'); return original.call(this, key, value) } })
    await f.page.getByRole('button', { name: '在线完成核销', exact: true }).click(); await f.page.getByRole('button', { name: '确认', exact: true }).click()
    await f.page.getByText('quota fixture', { exact: true }).first().waitFor()
    assert.equal(f.state.posts.length, 0); assert.equal(await f.page.getByRole('button', { name: '在线完成核销', exact: true }).isDisabled(), true)
  } finally { await f.close() }
})
