import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { readFile, mkdir } from 'node:fs/promises'
import { createHash } from 'node:crypto'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { resolve, sep, extname } from 'node:path'
// Serve real SpringTemplateEngine output unchanged, with all shipped header/footer assets.
// Authentication/session/model are synthetic and every business API remains intercepted.
const directory = process.env.GAS_M4_TEMPLATE_EVIDENCE_DIR
const enabled = !!directory && !!process.env.PLAYWRIGHT_MODULE
const actor = '9007199254740993', frameworkToken = 'fixture-framework-template-token'
const staticRoot = resolve(fileURLToPath(new URL('../../main/resources/static/', import.meta.url)))
let server, browser, origin
before(async () => {
  if (!enabled) return
  const digest = bytes => createHash('sha256').update(bytes).digest('hex')
  let inputs = ''
  for (const name of ['templates/gas/refund/page.html', 'templates/include.html']) {
    const bytes = await readFile(new URL('../../main/resources/' + name, import.meta.url))
    inputs += digest(bytes) + '  ' + name + '\n'
  }
  const html = Object.fromEntries(await Promise.all(['root', 'context', 'empty', 'missing-token'].map(async name => {
    const bytes = await readFile(resolve(directory, name + '.html'))
    const proof = await readFile(resolve(directory, name + '.html.sha256'), 'utf8')
    assert.equal(proof, inputs + digest(bytes) + '  ' + name + '.html\n', 'Re-render changed inputs or mismatched HTML before browser verification')
    return [name, bytes]
  })))
  server = createServer(async (req, res) => {
    try {
      const url = new URL(req.url, 'http://fixture.invalid')
      const prefixed = url.pathname.startsWith('/refund-fixture/')
      const pathname = prefixed ? url.pathname.slice('/refund-fixture'.length) : url.pathname
      if (pathname === '/gas/refund/page') {
        const variant = prefixed ? 'context' : ['empty', 'missing-token'].includes(url.searchParams.get('fixture')) ? url.searchParams.get('fixture') : 'root'
        res.setHeader('Content-Type', 'text/html; charset=utf-8'); res.end(html[variant]); return
      }
      if (pathname === '/favicon.ico') { res.writeHead(204); res.end(); return }
      const path = resolve(staticRoot, '.' + decodeURIComponent(pathname)), extension = extname(path)
      const types = { '.js': 'text/javascript', '.css': 'text/css', '.png': 'image/png', '.jpg': 'image/jpeg', '.gif': 'image/gif', '.svg': 'image/svg+xml', '.woff': 'font/woff', '.woff2': 'font/woff2', '.ttf': 'font/ttf', '.eot': 'application/vnd.ms-fontobject', '.ico': 'image/x-icon' }
      if (!path.startsWith(staticRoot + sep) || !types[extension]) { res.writeHead(404); res.end(); return }
      const bytes = await readFile(path); res.setHeader('Content-Type', types[extension]); res.end(bytes)
    } catch (_) { res.writeHead(404); res.end() }
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve)); origin = `http://127.0.0.1:${server.address().port}`
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
  browser = await chromium.launch({ headless: true })
})
after(async () => { await browser?.close(); if (server) await new Promise(resolve => server.close(resolve)) })
async function fixture(base = '', variant = '') {
  const context = await browser.newContext({ viewport: { width: 1100, height: 850 } })
  const state = { posts: [], queries: 0, bootstraps: 0, errors: [], missing: [], unexpected: [], receipt: null, key: null }
  await context.route('**/*', async route => {
    const request = route.request(), url = new URL(request.url())
    if (url.origin !== origin) { state.unexpected.push(url.origin); return route.abort('blockedbyclient') }
    if (url.pathname === base + '/gas/refund/context') {
      state.bootstraps++
      return route.fulfill({ json: { code: 0, data: { actorId: actor, csrfToken: 'c'.repeat(32) } } })
    }
    if (url.pathname === base + '/gas/refund/order/ORDER-1') {
      assert.equal(request.headers()['x-refund-actor'], actor)
      assert.equal(request.headers()['x-refund-context'], 'c'.repeat(32))
      if (request.method() === 'POST') {
        assert.equal(request.headers()['x-csrf-token'], frameworkToken)
        const body = request.postDataJSON(); state.posts.push(body); state.key = body.requestKey
        state.receipt = { refundNo: 'RF-RENDERED', status: 'PROCESSING', orderStatus: 'REFUNDING', reviewRequired: false, amount: 88 }
        return route.fulfill({ json: { code: 0, data: state.receipt } })
      }
      state.queries++
      return route.fulfill({ json: { code: 0, data: { orderNo: 'ORDER-1', orderStatus: state.receipt ? 'REFUNDING' : 'PAID', payAmount: 88,
        canApply: !state.receipt, latest: state.receipt, requested: url.searchParams.get('requestKey') === state.key ? state.receipt : null } } })
    }
    if (base && !url.pathname.startsWith(base + '/') && url.pathname !== '/favicon.ico') { state.unexpected.push(url.pathname); return route.abort('blockedbyclient') }
    return route.continue()
  })
  const page = await context.newPage()
  page.on('pageerror', error => state.errors.push(error.message))
  page.on('response', response => { if (response.status() >= 400) state.missing.push(new URL(response.url()).pathname) })
  await page.goto(origin + base + '/gas/refund/page' + (variant ? '?fixture=' + variant : ''))
  return { context, page, state }
}
const ready = page => page.locator('#refresh-refund:not([disabled])').waitFor()
for (const base of ['', '/refund-fixture']) {
  test('actual rendered page and complete shared assets support confirmation at ' + (base || 'root'), { skip: !enabled }, async () => {
    const f = await fixture(base)
    try {
      await ready(f.page)
      assert.equal(await f.page.evaluate(() => window.ctx), base + '/')
      assert.equal(await f.page.evaluate(() => typeof window.jQuery === 'function' && typeof window.jQuery.modal.confirm === 'function'), true)
      assert.equal(await f.page.locator('#refund-page').getAttribute('data-actor-id'), actor)
      assert.equal(await f.page.locator('meta[name="csrf-token"]').getAttribute('content'), frameworkToken)
      assert.equal(await f.page.locator('#order-search').getAttribute('action'), base + '/gas/refund/page')
      await f.page.locator('#refund-reason').fill('真实模板模拟退款')
      await f.page.locator('#apply-refund').click(); await f.page.locator('#refund-confirm[open]').waitFor()
      assert.equal(f.state.posts.length, 0)
      await f.page.locator('#confirm-no').click(); await ready(f.page)
      await f.page.locator('#apply-refund').click(); await f.page.locator('#confirm-yes').click()
      await f.page.getByText('退款处理中，禁止核销；请刷新状态', { exact: true }).waitFor()
      assert.equal(f.state.posts.length, 1); assert.deepEqual(Object.keys(f.state.posts[0]).sort(), ['reason', 'requestKey'])
      const stored = await f.page.evaluate(actor => JSON.parse(localStorage.getItem(`gas:m4:admin-refund-attempt:${actor}:ORDER-1`)), actor)
      assert.equal(stored.actorId, actor); assert.equal(stored.requestKey, f.state.posts[0].requestKey)
      assert.equal(f.state.bootstraps, 1); assert.deepEqual(f.state.errors, []); assert.deepEqual(f.state.missing, []); assert.deepEqual(f.state.unexpected, [])
      if (process.env.GAS_M4_UI_EVIDENCE_DIR) {
        await mkdir(process.env.GAS_M4_UI_EVIDENCE_DIR, { recursive: true })
        await f.page.screenshot({ path: process.env.GAS_M4_UI_EVIDENCE_DIR + (base ? '/rendered-context.png' : '/rendered-root.png'), fullPage: true })
      }
    } finally { await f.context.close() }
  })
}
test('actual empty search renders without bootstrapping and navigates through the real GET form', { skip: !enabled }, async () => {
  const f = await fixture('', 'empty')
  try {
    await f.page.getByText('请输入订单号查询。', { exact: true }).waitFor()
    assert.equal(f.state.bootstraps, 0); assert.equal(f.state.queries, 0)
    assert.equal(await f.page.locator('#apply-refund').isDisabled(), true)
    await f.page.locator('#order-input').fill('ORDER-1')
    await f.page.getByRole('button', { name: '查询订单', exact: true }).click()
    await f.page.waitForURL('**/gas/refund/page?orderNo=ORDER-1'); await ready(f.page)
    assert.equal(f.state.bootstraps, 1); assert.equal(await f.page.locator('#current-order').textContent(), 'ORDER-1')
    assert.deepEqual(f.state.errors, []); assert.deepEqual(f.state.missing, []); assert.deepEqual(f.state.unexpected, [])
  } finally { await f.context.close() }
})
test('actual missing-token header remains read-only with complete framework scripts', { skip: !enabled }, async () => {
  const f = await fixture('', 'missing-token')
  try {
    await ready(f.page); assert.equal(await f.page.locator('meta[name="csrf-token"]').getAttribute('content'), null)
    assert.equal(await f.page.locator('#apply-refund').isDisabled(), true); assert.equal(await f.page.locator('#new-refund').isDisabled(), true)
    await f.page.locator('#refresh-refund').click(); await ready(f.page)
    assert.ok(f.state.queries >= 2); assert.equal(f.state.posts.length, 0)
    assert.deepEqual(f.state.errors, []); assert.deepEqual(f.state.missing, []); assert.deepEqual(f.state.unexpected, [])
  } finally { await f.context.close() }
})
