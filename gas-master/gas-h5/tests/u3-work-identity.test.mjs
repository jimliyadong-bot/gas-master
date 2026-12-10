import assert from 'node:assert/strict'
import { test, before, after } from 'node:test'
import { pathToFileURL } from 'node:url'
import { mkdtemp } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { createServer } from 'vite'
import { workIdentityKey, assertNoPriorWorkDraft } from '../src/utils/work-identity.js'

const me = (role = 'MEMBER', phoneBound = true) => ({ role, phoneBound, memberId: '71', authVersion: '2', bindingId: role === 'MEMBER' ? null : '8', stationId: role === 'MEMBER' ? null : '1', stationName: '测试站点', nickname: '测试用户', phone: '139****0071' })
const storage = entries => { const values = new Map(entries); return { get length() { return values.size }, key: i => [...values.keys()][i], getItem: key => values.get(key) ?? null } }
test('work drafts include member, binding, version and station; legacy identity rejected', () => {
  assert.equal(workIdentityKey(me('STAFF')), 'h5v1:71:8:2:1')
  assert.throws(() => workIdentityKey({ role: 'STAFF', userId: 71, stationId: 1 }))
  assert.throws(() => workIdentityKey(me('MEMBER')))
})
test('unknown prior and damaged drafts survive without inheritance', () => {
  for (const raw of ['{broken', JSON.stringify({ version: 2, pending: true }), JSON.stringify({ version: 1, pending: false })]) {
    const s = storage([['draft:h5v1:71:8:1:1', raw]])
    assert.throws(() => assertNoPriorWorkDraft(s, 'draft:', 'draft:h5v1:71:8:2:1', '71'))
    assert.equal(s.getItem(s.key(0)), raw)
  }
})
test('other H5 members do not block writes; old backend namespace remains protected', () => {
  assert.doesNotThrow(() => assertNoPriorWorkDraft(storage([['draft:h5v1:72:8:1:1', '{broken']]), 'draft:', 'draft:h5v1:71:8:2:1', '71'))
  assert.throws(() => assertNoPriorWorkDraft(storage([['draft:71:1', '{broken']]), 'draft:', 'draft:h5v1:71:8:2:1', '71'))
})

const enabled = !!process.env.PLAYWRIGHT_MODULE
let server, browser, origin
before(async () => {
  if (!enabled) return
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
  server = await createServer({ cacheDir: await mkdtemp(join(tmpdir(), 'gas-u3-vite-')), server: { host: '127.0.0.1', port: 0, strictPort: true }, logLevel: 'error' })
  await server.listen(); origin = 'http://127.0.0.1:' + server.httpServer.address().port
  browser = await chromium.launch({ headless: true })
})
after(async () => { try { await browser?.close() } finally { await server?.close() } })
async function pageFor(profile) {
  const context = await browser.newContext({ viewport: { width: 390, height: 844 } })
  await context.addInitScript(() => localStorage.setItem('h5_token', 'owned-A'))
  const page = await context.newPage(); page.setDefaultTimeout(10000)
  const calls = []
  await page.route('**/api/h5/**', async route => {
    const path = new URL(route.request().url()).pathname; calls.push(path)
    if (path === '/api/h5/c/me') return route.fulfill({ contentType: 'application/json', body: JSON.stringify({ code: 0, data: profile }) })
    if (path === '/api/h5/c/order/list') return route.fulfill({ json: { code: 0, rows: [] } })
    if (path === '/api/h5/s/workbench') return route.fulfill({ json: { code: 0, data: { myShift: false, activeShift: null } } })
    return route.fulfill({ status: 500, body: '{}' })
  })
  return { context, page, calls }
}
for (const [role, button] of [['MEMBER', '扫码加气'], ['STAFF', '员工工作台'], ['STATION_ADMIN', '本站采购 / 补货 / 库存']]) {
  test(`browser home entry follows live ${role} identity`, { skip: !enabled }, async () => {
    const { context, page } = await pageFor(me(role))
    try {
      await page.goto(origin + '/index'); await page.getByRole('button', { name: button, exact: true }).waitFor()
      assert.equal(await page.locator('input[type=password]').count(), 0)
      if (role !== 'MEMBER') assert.equal(await page.getByRole('button', { name: '会员码', exact: true }).count(), 0)
    } finally { await context.close() }
  })
}
test('browser phone gate and unauthorized routes only request data allowed at the destination', { skip: !enabled }, async () => {
  for (const [profile, path, destination] of [[me('MEMBER', false), '/staff', '/bind'], [me(), '/staff', '/staff/bind'], [me(), '/manager', '/index'], [me('STAFF'), '/orders', '/index']]) {
    const { context, page, calls } = await pageFor(profile)
    try {
      await page.goto(origin + path); await page.waitForURL(origin + destination)
      assert.equal(calls.some(p => /^\/api\/h5\/[sm]\//.test(p) && !(profile.role === 'STAFF' && p === '/api/h5/s/workbench')), false)
      assert.equal(await page.locator('input[type=password]').count(), 0)
    } finally { await context.close() }
  }
})
test('browser old 401 cannot clear newly selected token', { skip: !enabled }, async () => {
  const { context, page } = await pageFor(me())
  try {
    await page.goto(origin + '/index'); await page.getByRole('button', { name: '扫码加气', exact: true }).waitFor()
    let held, start
    const started = new Promise(resolve => { start = resolve })
    await page.route('**/api/h5/owned-held', route => { held = route; start() })
    await page.evaluate(() => { window.ownedResult = import('/src/api/request.js').then(({ default: request }) => request.get('/api/h5/owned-held')).then(() => 'success', () => 'rejected') })
    await started
    await page.evaluate(() => localStorage.setItem('h5_token', 'owned-B'))
    await held.fulfill({ status: 401, contentType: 'application/json', body: '{"msg":"expired A"}' })
    assert.equal(await page.evaluate(() => window.ownedResult), 'rejected')
    assert.equal(await page.evaluate(() => localStorage.getItem('h5_token')), 'owned-B')
    assert.equal(new URL(page.url()).pathname, '/index')
  } finally { await context.close() }
})
