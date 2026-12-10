import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { mkdtemp } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createServer } from 'vite'

// Real Vue pages/browser cookies, all /api requests intercepted. No business backend or DB.
const enabled = !!process.env.PLAYWRIGHT_MODULE
let server, browser, origin
before(async () => {
  if (!enabled) return
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
  server = await createServer({ cacheDir: await mkdtemp(join(tmpdir(), 'gas-oauth-vite-')), server: { host: '127.0.0.1', port: 0 }, logLevel: 'error' })
  await server.listen()
  origin = `http://127.0.0.1:${server.httpServer.address().port}`
  browser = await chromium.launch({ headless: true })
})
after(async () => { try { await browser?.close() } finally { await server?.close() } })


test('homepage starts official-account authorization through the backend', { skip: !enabled }, async () => {
  const page = await browser.newPage({ viewport: { width: 390, height: 844 } })
  try {
    await page.route('**/api/h5/wx/authorize?**', route => route.fulfill({ contentType: 'text/plain', body: 'OAuth redirect' }))
    await page.goto(origin + '/index')
    await page.getByRole('button', { name: '微信授权登录' }).click()
    await page.waitForURL('**/api/h5/wx/authorize?**')
    const target = new URL(page.url())
    assert.deepEqual([...target.searchParams], [['redirect', '/index']])
  } finally {
    await page.close()
  }
})

test('OAuth exchange sends the code in the POST body and only stores a returned token', { skip: !enabled }, async t => {
  const page = await browser.newPage()
  t.after(() => page.close())
  let token = 'browser-fixture'
  let exchange
  await page.route('**/api/h5/wx/exchange**', async route => {
    exchange = route.request()
    await route.fulfill({ json: { code: 0, data: token } })
  })
  await page.route('**/api/h5/c/me', route => route.fulfill({ json: { code: 0, data: { role: 'MEMBER', phoneBound: false } } }))
  await page.route('**/api/h5/wx/authorize?**', route => route.fulfill({ body: 'authorization' }))
  await page.goto(origin + '/index?h5_code=one-use')
  await page.waitForURL(origin + '/index')
  assert.equal(exchange.method(), 'POST')
  assert.equal(new URL(exchange.url()).search, '')
  assert.equal(exchange.postData(), 'code=one-use')
  assert.equal(await page.evaluate(() => localStorage.getItem('h5_token')), token)
  token = null
  await page.goto(origin + '/index?h5_code=incomplete')
  await page.waitForURL('**/oauth-error?**')
  await page.getByRole('button', { name: '重新授权' }).click()
  await page.waitForURL('**/api/h5/wx/authorize?**')
  assert.equal(await page.evaluate(() => localStorage.getItem('h5_token')), 'browser-fixture')
})

test('a second rejected identity stops automatic OAuth and retains the scanned station', { skip: !enabled }, async t => {
  const page = await browser.newPage()
  t.after(() => page.close())
  let authorizations = 0
  await page.addInitScript(() => localStorage.setItem('h5_token', 'fixture-identity'))
  await page.route('**/api/h5/c/me', route => route.fulfill({ status: 401, json: { msg: 'fixture rejected' } }))
  await page.route('**/api/h5/wx/authorize?**', route => {
    authorizations++
    return route.fulfill({ contentType: 'text/plain', body: 'fixture authorization' })
  })
  await page.goto(origin + '/station/owned-station')
  await page.waitForURL('**/api/h5/wx/authorize?**')
  assert.equal(new URL(page.url()).searchParams.get('redirect'), '/station/owned-station')
  await page.goto(origin + '/station/owned-station')
  await page.waitForURL('**/oauth-error?**')
  assert.equal(authorizations, 1)
  assert.equal(new URL(page.url()).searchParams.get('target'), '/station/owned-station')
  await page.getByRole('button', { name: '重新授权' }).click()
  await page.waitForURL('**/api/h5/wx/authorize?**')
  assert.equal(authorizations, 2)
})
